package org.easyssf.receiver.spring.boot.autoconfigure;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.event.SsfEventFamily;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.receiver.event.SsfEventAction;
import org.easyssf.receiver.event.SsfEventActionHandler;
import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.event.SsfLoggingEventAction;
import org.easyssf.receiver.metrics.SsfReceiverMetrics;
import org.easyssf.receiver.poll.SsfPollAckStore;
import org.easyssf.receiver.poll.SsfPoller;
import org.easyssf.receiver.session.SsfSessionTerminationEventHandler;
import org.easyssf.receiver.set.InMemorySsfJtiDedupStore;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfJtiDedupStore;
import org.easyssf.receiver.set.SsfSetPolicies;
import org.easyssf.receiver.set.SsfSetPolicy;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.set.SsfSetVerifier;
import org.easyssf.receiver.spring.boot.SsfReceiverLifecycle;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties.OidcClient.SessionAction;
import org.easyssf.receiver.spring.boot.SsfTransmitterCustomizer;
import org.easyssf.receiver.spring.boot.SsfTransmitterFactory;
import org.easyssf.receiver.spring.boot.SsfTransmitterProperties;
import org.easyssf.receiver.stream.SsfReceiverStream;
import org.easyssf.receiver.stream.SsfStreamClient;
import org.easyssf.receiver.stream.SsfStreamRegistrar;
import org.easyssf.receiver.stream.SsfStreamVerification;
import org.easyssf.receiver.thread.SsfReceiverThreads;
import org.easyssf.receiver.transmitter.SsfClientAssertionProvider;
import org.easyssf.receiver.transmitter.SsfTransmitter;
import org.easyssf.receiver.transmitter.SsfTransmitterMetadataResolver;
import org.easyssf.receiver.transmitter.SsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.SsfTransmitters;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.Ordered;

/**
 * {@link AutoConfiguration Auto-configuration} for the parts of the SSF receiver that do
 * not depend on the web stack: verification, de-duplication and dispatching of SETs,
 * stream management and POLL delivery.
 *
 * <p>
 * The parts of the {@link SsfTransmitter#DEFAULT_NAME default} transmitter, configured at
 * {@code easyssf.receiver.*}, are beans, so each of them can be replaced by a bean of its
 * type. The transmitters configured at {@code easyssf.receiver.transmitters.<name>.*} are
 * built by the {@link SsfTransmitterFactory} and customized with
 * {@link SsfTransmitterCustomizer} beans. All of them are available from the
 * {@link SsfTransmitters} bean.
 *
 * <p>
 * Like all auto-configurations of the receiver it has the lowest precedence: they are
 * sorted behind the auto-configurations of Spring Boot before {@code after} and
 * {@code before} are applied. Otherwise naming an auto-configuration of Spring Boot in
 * {@code afterName} would move it ahead of others it has to come after.
 */
@AutoConfiguration
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass(SsfSetProcessor.class)
@ConditionalOnBooleanProperty(name = "easyssf.receiver.enabled", matchIfMissing = true)
@EnableConfigurationProperties(SsfReceiverProperties.class)
public final class SsfReceiverAutoConfiguration {

    private static final String DEFAULT_ISSUER_PROPERTY = "easyssf.receiver.transmitter-issuer";

    private static final Log logger = LogFactory.getLog(SsfReceiverAutoConfiguration.class);

    /**
     * Registers the configured event families and event type aliases before any bean
     * resolves event types or reads a property that names a family.
     */
    SsfReceiverAutoConfiguration(SsfReceiverProperties properties) {
        properties.getEventFamilies().forEach((name, namespace) -> {
            try {
                SsfEventFamily.register(name, namespace);
            }
            catch (IllegalArgumentException ex) {
                throw new InvalidConfigurationPropertyValueException("easyssf.receiver.event-families." + name,
                        namespace, ex.getMessage());
            }
        });
        properties.getEventAliases().forEach((alias, uri) -> {
            try {
                SsfEventTypes.registerAlias(alias, uri);
            }
            catch (IllegalArgumentException ex) {
                throw new InvalidConfigurationPropertyValueException("easyssf.receiver.event-aliases." + alias, uri,
                        ex.getMessage());
            }
        });
    }

    @Bean
    @ConditionalOnMissingBean(SsfHttpClient.class)
    JdkSsfHttpClient ssfHttpClient(SsfReceiverProperties properties, ObjectProvider<SslBundles> sslBundles,
            ObjectProvider<SsfReceiverThreads> threads) {
        threads.ifAvailable((managed) -> JdkSsfHttpClient.setTimeoutThreadFactory(managed.httpTimeout()));
        SsfReceiverProperties.Http http = properties.getHttp();
        SslBundle sslBundle = SsfTransmitterFactory.sslBundle(http, sslBundles.getIfAvailable());
        JdkSsfHttpClient httpClient = new JdkSsfHttpClient(
                (http.getConnectTimeout() != null) ? http.getConnectTimeout()
                        : SsfReceiverProperties.Http.DEFAULT_TIMEOUT,
                (http.getReadTimeout() != null) ? http.getReadTimeout() : SsfReceiverProperties.Http.DEFAULT_TIMEOUT,
                (sslBundle != null) ? sslBundle.createSslContext() : null);
        httpClient.setUserAgent(http.getUserAgent());
        httpClient.setMaxResponseSize(http.getMaxResponseSize().toBytes());
        return httpClient;
    }

    // ---- the default transmitter, configured at easyssf.receiver.*

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(DEFAULT_ISSUER_PROPERTY)
    SsfTransmitterMetadataResolver ssfTransmitterMetadataResolver(SsfReceiverProperties properties,
            SsfHttpClient httpClient) {
        return SsfTransmitterFactory.metadataResolver(SsfTransmitter.DEFAULT_NAME, properties, httpClient);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(DEFAULT_ISSUER_PROPERTY)
    SsfReceiverStream ssfReceiverStream() {
        return new SsfReceiverStream();
    }

    /**
     * Applies the actions of the application to the events that 'event-actions' maps to
     * them, in any application: one that logs users in or not. An action of the
     * application with the name of one of the starter takes its place. 'log' is applied
     * here as well, as it needs no sessions. The other actions of the starter are for the
     * sessions of an application that logs users in and are applied by the OIDC client
     * integration; where that is not there, the action of an event the configuration maps
     * to one of them is not applied, which is said when the application starts.
     */
    @Bean
    @ConditionalOnMissingBean
    SsfEventActionHandler ssfEventActionHandler(SsfReceiverProperties properties,
            ObjectProvider<SsfEventAction> actions, ObjectProvider<SsfSessionTerminationEventHandler> sessions) {
        Map<String, SsfEventAction> byName = new LinkedHashMap<>();
        actions.orderedStream().forEach((action) -> byName.putIfAbsent(action.name(), action));
        Set<String> known = new TreeSet<>(byName.keySet());
        for (SessionAction action : SessionAction.values()) {
            known.add(action.actionName());
        }
        byName.putIfAbsent(SsfLoggingEventAction.NAME, new SsfLoggingEventAction());
        Map<String, SsfEventAction> mapped = new LinkedHashMap<>();
        properties.resolvedEventActions().forEach((eventType, name) -> {
            SsfEventAction action = byName.get(name);
            if (action != null) {
                mapped.put(eventType, action);
            }
            else if (!known.contains(name)) {
                String alias = SsfEventTypes.aliasOf(eventType);
                throw new InvalidConfigurationPropertyValueException(
                        "easyssf.receiver.event-actions." + ((alias != null) ? alias : "[" + eventType + "]"), name,
                        "There is no such action. Known are " + known
                                + "; an application adds one as a SsfEventAction bean with that name");
            }
        });
        // whether there is one, not which: an application may have several
        if (sessions.stream().findAny().isEmpty()) {
            // not for the defaults, which every application has: for what the
            // configuration says itself
            properties.configuredEventActions().forEach((eventType, name) -> {
                if (!byName.containsKey(name)) {
                    logger.warn("easyssf.receiver.event-actions maps " + SsfEventTypes.aliasOf(eventType) + " to '"
                            + name + "', which is an action for the sessions of an application that logs users in "
                            + "(easyssf.receiver.oidc-client): there are none here, so the action is not applied. "
                            + "What other handlers do with the event is not changed by this. Map it to 'log' or "
                            + "to an action of the application, or to 'ignore'");
                }
            });
        }
        return new SsfEventActionHandler(mapped);
    }

    @Bean
    @ConditionalOnMissingBean(SsfSetVerifier.class)
    @ConditionalOnProperty(DEFAULT_ISSUER_PROPERTY)
    NimbusSsfSetVerifier ssfSetVerifier(SsfReceiverProperties properties, SsfHttpClient httpClient,
            SsfTransmitterMetadataResolver metadataResolver, SsfReceiverStream receiverStream) {
        return SsfTransmitterFactory.verifier(SsfTransmitter.DEFAULT_NAME, properties, httpClient, metadataResolver,
                receiverStream);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(DEFAULT_ISSUER_PROPERTY)
    SsfStreamVerification ssfStreamVerification(SsfReceiverStream receiverStream) {
        return SsfTransmitterFactory.streamVerification(receiverStream);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(DEFAULT_ISSUER_PROPERTY)
    SsfTransmitterTokenProvider ssfTransmitterTokenProvider(SsfReceiverProperties properties, SsfHttpClient httpClient,
            ObjectProvider<SsfClientAssertionProvider> clientAssertionProvider) {
        return SsfTransmitterFactory.tokenProvider(SsfTransmitter.DEFAULT_NAME, properties, httpClient,
                clientAssertionProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(DEFAULT_ISSUER_PROPERTY)
    SsfStreamClient ssfStreamClient(SsfHttpClient httpClient, SsfTransmitterTokenProvider tokenProvider,
            SsfTransmitterMetadataResolver metadataResolver) {
        return SsfTransmitterFactory.streamClient(httpClient, tokenProvider, metadataResolver);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(DEFAULT_ISSUER_PROPERTY)
    @Conditional(StreamRegistrationCondition.class)
    SsfStreamRegistrar ssfStreamRegistrar(SsfReceiverProperties properties, SsfStreamClient streamClient,
            SsfReceiverStream receiverStream) {
        return SsfTransmitterFactory.streamRegistrar(SsfTransmitter.DEFAULT_NAME, properties, streamClient,
                receiverStream);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(DEFAULT_ISSUER_PROPERTY)
    @ConditionalOnProperty(name = "easyssf.receiver.delivery-method", havingValue = "poll")
    SsfPoller ssfPoller(SsfReceiverProperties properties, SsfHttpClient httpClient,
            SsfTransmitterTokenProvider tokenProvider, SsfSetProcessor processor, SsfReceiverStream receiverStream,
            ObjectProvider<SsfReceiverMetrics> metrics, ObjectProvider<SsfPollAckStore> ackStore,
            ObjectProvider<SslBundles> sslBundles) {
        SsfHttpClient pollClient = SsfTransmitterFactory.pollHttpClient(SsfTransmitter.DEFAULT_NAME, properties,
                httpClient, properties.getHttp(),
                SsfTransmitterFactory.sslBundle(properties.getHttp(), sslBundles.getIfAvailable()));
        return SsfTransmitterFactory.poller(SsfTransmitter.DEFAULT_NAME, properties, pollClient, tokenProvider,
                processor, receiverStream, metrics.getIfAvailable(), ackStore.getIfAvailable());
    }

    // ---- shared by all transmitters

    @Bean
    @ConditionalOnMissingBean(SsfJtiDedupStore.class)
    @ConditionalOnBooleanProperty(name = "easyssf.receiver.dedup.enabled", matchIfMissing = true)
    InMemorySsfJtiDedupStore ssfJtiDedupStore(SsfReceiverProperties properties) {
        InMemorySsfJtiDedupStore store = new InMemorySsfJtiDedupStore(properties.getDedup().getCapacity());
        store.setLease(properties.getDedup().getLease());
        return store;
    }

    /**
     * Processes the SETs of every transmitter: the issuer of a SET selects the
     * transmitter that verifies it. The transmitters are looked up when the first SET
     * arrives, as the pollers of the transmitters need the processor.
     */
    @Bean
    @ConditionalOnMissingBean
    SsfSetProcessor ssfSetProcessor(SsfReceiverProperties properties, ObjectProvider<SsfTransmitters> transmitters,
            ObjectProvider<SsfJtiDedupStore> dedupStore, ObjectProvider<SsfEventHandler> handlers,
            ObjectProvider<SsfReceiverMetrics> metrics, ObjectProvider<SsfReceiverThreads> threads) {
        SsfJtiDedupStore store = properties.getDedup().isEnabled() ? dedupStore.getIfAvailable() : null;
        // the transmitters are created after the processor, hence not a reference to
        // their verifier
        SsfSetVerifier verifier = new SsfSetVerifier() {

            @Override
            public SsfEventToken verify(String encodedSet) {
                return transmitters.getObject().verifier().verify(encodedSet);
            }

            @Override
            public boolean knowsIssuer(String issuer) {
                return transmitters.getObject().verifier().knowsIssuer(issuer);
            }

        };
        SsfSetProcessor processor = new SsfSetProcessor(verifier, store, handlers.orderedStream().toList());
        if (store != null) {
            // a handler may run longer than the lease: the claim is renewed meanwhile
            processor.setClaimRenewal(properties.getDedup().getLease().dividedBy(3));
        }
        threads.ifAvailable((managed) -> processor.setClaimRenewalThreadFactory(managed.claimRenewal()));
        processor.setMetrics(metrics.getIfAvailable(() -> SsfReceiverMetrics.NOOP));
        processor.setStreamVerifications((issuer) -> transmitters.getObject().streamVerification(issuer));
        processor.setUnderstoodSubjectMembers(Set.copyOf(properties.getUnderstoodSubjectMembers()));
        processor.setCriticalSubjectMembers((issuer) -> transmitters.getObject().criticalSubjectMembers(issuer));
        processor.setSubjectIssuers((issuer) -> transmitters.getObject().subjectIssuers(issuer));
        return processor;
    }

    /**
     * The transmitters of the receiver: the default one assembled from its beans, the
     * named ones built from their properties.
     */
    @Bean
    @ConditionalOnMissingBean
    SsfTransmitters ssfTransmitters(SsfReceiverProperties properties, SsfHttpClient httpClient,
            SsfSetProcessor processor, ObjectProvider<SsfReceiverMetrics> metrics,
            ObjectProvider<SsfTransmitterMetadataResolver> metadataResolver, ObjectProvider<SsfSetVerifier> verifier,
            ObjectProvider<SsfTransmitterTokenProvider> tokenProvider, ObjectProvider<SsfStreamClient> streamClient,
            ObjectProvider<SsfReceiverStream> receiverStream, ObjectProvider<SsfStreamVerification> streamVerification,
            ObjectProvider<SsfStreamRegistrar> streamRegistrar, ObjectProvider<SsfPoller> poller,
            ObjectProvider<SsfTransmitterCustomizer> customizers, ObjectProvider<SsfPollAckStore> ackStore,
            ObjectProvider<SslBundles> sslBundles, ObjectProvider<SsfReceiverThreads> threads,
            ObjectProvider<SsfSetPolicy> setPolicies, ObjectProvider<SsfJtiDedupStore> dedupStore) {
        SslBundle sslBundle = SsfTransmitterFactory.sslBundle(properties.getHttp(), sslBundles.getIfAvailable());
        Map<String, SsfTransmitterProperties> configured;
        try {
            configured = properties.getConfiguredTransmitters();
        }
        catch (IllegalStateException ex) {
            throw new InvalidConfigurationPropertyValueException("easyssf.receiver.transmitters", null,
                    ex.getMessage());
        }
        if (configured.isEmpty()) {
            throw new InvalidConfigurationPropertyValueException(DEFAULT_ISSUER_PROPERTY, null,
                    "The issuer of the SSF transmitter must be configured, or transmitters under "
                            + "easyssf.receiver.transmitters. Set easyssf.receiver.enabled=false to switch the "
                            + "receiver off.");
        }
        List<SsfTransmitter> transmitters = new ArrayList<>();
        configured.forEach((name, transmitterProperties) -> {
            SsfTransmitter.Builder builder;
            if (SsfTransmitter.DEFAULT_NAME.equals(name) && transmitterProperties == properties) {
                builder = SsfTransmitter.builder(name, SsfTransmitterFactory.issuer(name, properties))
                    .metadataResolver(metadataResolver.getObject())
                    .verifier(verifier.getObject())
                    .tokenProvider(tokenProvider.getObject())
                    .streamClient(streamClient.getObject())
                    .receiverStream(receiverStream.getObject())
                    .streamVerification(streamVerification.getObject())
                    .streamRegistrar(streamRegistrar.getIfAvailable())
                    .poller(poller.getIfAvailable(), properties.getPoll().isAutoStartup())
                    .pushAuthorizationHeader(properties.getPush().getExpectedAuthHeader())
                    .subjectIssuers(properties.getSubjectIssuers());
            }
            else {
                builder = SsfTransmitterFactory.builder(name, transmitterProperties, httpClient, processor,
                        metrics.getIfAvailable(), ackStore.getIfAvailable(), properties.getHttp(), sslBundle);
            }
            // before the customizers, which may know better for one transmitter
            threads.ifAvailable((managed) -> {
                if (builder.poller() != null) {
                    builder.poller().setThreadFactory(managed.poller());
                }
                if (builder.streamRegistrar() != null) {
                    builder.streamRegistrar().setThreadFactory(managed.streamRegistrar());
                }
            });
            customizers.orderedStream().forEach((customizer) -> customizer.customize(builder));
            // after the customizers: whatever verifier the transmitter ends up with is
            // held to the age the properties say, then to the policies of the application
            if (builder.verifier() != null) {
                List<SsfSetPolicy> policies = new ArrayList<>();
                SsfTransmitterFactory.configuredMaxAge(name, transmitterProperties.getSetValidation())
                    .ifPresent(policies::add);
                setPolicies.orderedStream().forEach(policies::add);
                builder.verifier(SsfSetPolicies.apply(builder.verifier(), policies));
            }
            SsfTransmitter transmitter = builder.build();
            // said now and not with the first SET or poll: the stores in a database
            // keep an issuer of 255 characters, and the poller is known by the issuer.
            // Only of a store that is used: one for acknowledgements is there without a
            // poller as well, and one for processed SETs with de-duplication switched off
            try {
                if (properties.getDedup().isEnabled()) {
                    dedupStore.ifAvailable((store) -> store.requireStorableIssuer(transmitter.getIssuer()));
                }
                if (transmitter.getPoller() != null) {
                    ackStore.ifAvailable((store) -> store.requireStorableIssuer(transmitter.getIssuer()));
                }
            }
            catch (IllegalArgumentException ex) {
                // the default transmitter may be configured under transmitters.default
                String property = (transmitterProperties == properties) ? SsfTransmitterFactory.prefix(name)
                        : "easyssf.receiver.transmitters." + name + ".";
                throw new InvalidConfigurationPropertyValueException(property + "transmitter-issuer",
                        transmitter.getIssuer(), ex.getMessage());
            }
            transmitters.add(transmitter);
        });
        try {
            SsfTransmitters all = new SsfTransmitters(transmitters);
            if (all.all().size() > 1) {
                logger.info("SSF transmitters: " + all.all());
            }
            return all;
        }
        catch (IllegalArgumentException ex) {
            throw new InvalidConfigurationPropertyValueException("easyssf.receiver.transmitters", null,
                    ex.getMessage());
        }
    }

    /**
     * Starts and stops the stream registration and the periodic polling of every
     * transmitter with the application context.
     */
    @Bean
    @ConditionalOnMissingBean
    SsfReceiverLifecycle ssfReceiverLifecycle(SsfTransmitters transmitters) {
        return new SsfReceiverLifecycle(transmitters);
    }

    /**
     * Matches when the stream of the default transmitter is looked up or managed on
     * startup.
     */
    static class StreamRegistrationCondition extends AnyNestedCondition {

        StreamRegistrationCondition() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(name = "easyssf.receiver.stream.management", havingValue = "receiver")
        static class ManagedByReceiver {

        }

        @ConditionalOnProperty(name = "easyssf.receiver.stream.id")
        static class StreamIdConfigured {

        }

    }

}
