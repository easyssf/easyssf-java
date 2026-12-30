package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Executor;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.SsfTransmitterCustomizer;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticatorContribution;
import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.delivery.SsfSetDelivery;
import org.easyssf.transmitter.delivery.poll.SsfPollService;
import org.easyssf.transmitter.delivery.push.JdkSsfSetPusher;
import org.easyssf.transmitter.delivery.push.SsfHttpSetPusher;
import org.easyssf.transmitter.delivery.push.SsfPushAuthorizer;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.metadata.SseTransmitterMetadataProvider;
import org.easyssf.transmitter.metadata.SsfTransmitterMetadataProvider;
import org.easyssf.transmitter.metrics.SsfTransmitterMetrics;
import org.easyssf.transmitter.observation.SsfTransmitterObservations;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxListener;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverSettings;
import org.easyssf.transmitter.receiver.SsfReceiverSettingsException;
import org.easyssf.transmitter.registry.SsfTransmitterResolver;
import org.easyssf.transmitter.registry.SsfTransmitters;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.set.SsfSetFactory;
import org.easyssf.transmitter.set.SsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.spring.boot.SsfProperties;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.easyssf.transmitter.spring.boot.transaction.SsfAfterCommitExecutor;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.InMemorySsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfEventMapper;
import org.easyssf.transmitter.stream.SsfPushEndpointPolicy;
import org.easyssf.transmitter.stream.SsfSecretStore;
import org.easyssf.transmitter.stream.SsfStreamEventFilter;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfSubjectMapper;
import org.easyssf.transmitter.stream.SsfSubjectMatcher;
import org.easyssf.transmitter.thread.SsfTransmitterThreads;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.io.Resource;
import org.springframework.util.ClassUtils;

/**
 * {@link AutoConfiguration Auto-configuration} for the parts of the SSF transmitter that
 * do not depend on the web stack: its settings and signing key, the stores of streams,
 * subject registrations and undelivered SETs, push delivery and the authentication of
 * receivers.
 *
 * <p>
 * The transmitter configured at {@code easyssf.transmitter.*} is a bean, and so is each
 * of its parts, which a bean of its type replaces. An application with several
 * transmitters, one for each tenant, declares them as {@link SsfTransmitter} beans built
 * with the shared stores, or declares a {@link SsfTransmitterResolver} that finds them
 * where they are kept. The {@link SsfTransmitters} bean holds every transmitter bean.
 *
 * <p>
 * Like all auto-configurations of easyssf it has the lowest precedence, see the one of
 * the receiver.
 */
@AutoConfiguration
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass(SsfTransmitter.class)
@ConditionalOnBooleanProperty(name = "easyssf.transmitter.enabled", matchIfMissing = true)
@EnableConfigurationProperties({ SsfTransmitterProperties.class, SsfProperties.class })
public final class SsfTransmitterAutoConfiguration {

    private static final String ISSUER_PROPERTY = "easyssf.transmitter.issuer";

    private static final Log logger = LogFactory.getLog(SsfTransmitterAutoConfiguration.class);

    /**
     * Registers the event families and event type aliases of {@code easyssf.*} before any
     * bean resolves event types.
     */
    SsfTransmitterAutoConfiguration(SsfProperties sharedProperties) {
        sharedProperties.apply();
    }

    // ---- what transmitters share

    @Bean
    @ConditionalOnMissingBean
    SsfStreamStore ssfStreamStore() {
        return new InMemorySsfStreamStore();
    }

    @Bean
    @ConditionalOnMissingBean
    SsfStreamSubjectStore ssfStreamSubjectStore() {
        return new InMemorySsfStreamSubjectStore();
    }

    @Bean
    @ConditionalOnMissingBean
    SsfOutboxStore ssfOutboxStore() {
        return new InMemorySsfOutboxStore();
    }

    /**
     * What is known of the receivers. The receivers of
     * {@code easyssf.transmitter.receivers.*} are registered for the one transmitter of
     * the application, as its settings name it; an application registers further ones,
     * also for other transmitters, at this bean.
     */
    @Bean
    @ConditionalOnMissingBean
    SsfReceiverRegistrationStore ssfReceiverRegistrationStore(SsfTransmitterProperties properties,
            ObjectProvider<SsfTransmitterSettings> settings) {
        SsfReceiverRegistrationStore store = new InMemorySsfReceiverRegistrationStore();
        registerConfigured(store, properties, settings);
        return store;
    }

    /**
     * Registers the receivers of the configuration for the transmitter of the
     * application, in whatever store there is.
     */
    static void registerConfigured(SsfReceiverRegistrationStore store, SsfTransmitterProperties properties,
            ObjectProvider<SsfTransmitterSettings> settings) {
        SsfTransmitterSettings transmitter = settings.getIfUnique();
        if (transmitter != null) {
            try {
                SsfReceiverSettings.register(store, transmitter, receiverSettings(properties));
            }
            catch (SsfReceiverSettingsException ex) {
                throw invalid(properties, ex);
            }
        }
    }

    /**
     * The receivers of the properties as the library takes them; what they have to be
     * like is decided there, for every framework alike.
     */
    static List<SsfReceiverSettings> receiverSettings(SsfTransmitterProperties properties) {
        List<SsfReceiverSettings> receivers = new ArrayList<>();
        properties.getReceivers().forEach((name, receiver) -> receivers.add(receiverSettings(name, receiver)));
        return receivers;
    }

    private static SsfReceiverSettings receiverSettings(String name, SsfTransmitterProperties.Receiver receiver) {
        return receiverSettingsBuilder(name, receiver).build();
    }

    /**
     * A receiver of the properties, for whoever knows more of it: the authorization
     * server a client registration names.
     */
    static SsfReceiverSettings.Builder receiverSettingsBuilder(String name,
            SsfTransmitterProperties.Receiver receiver) {
        String property = "easyssf.transmitter.receivers." + name;
        SsfReceiverRegistration.Builder registration = SsfReceiverRegistration.builder(name)
            .audience(receiver.getAudience())
            // no access is none, which the library refuses
            .access((receiver.getAccess() != null) ? receiver.getAccess() : SsfReceiverAccess.NONE);
        if (!receiver.getEvents().isEmpty()) {
            try {
                registration.events(receiver.getEvents());
            }
            catch (IllegalArgumentException ex) {
                throw new InvalidConfigurationPropertyValueException(property + ".events", receiver.getEvents(),
                        ex.getMessage());
            }
        }
        if (!receiver.getDeliveryMethods().isEmpty()) {
            registration.deliveryMethods(receiver.getDeliveryMethods());
        }
        if (receiver.getProfile() != null) {
            registration.profile(receiver.getProfile());
        }
        registration.minVerificationInterval(receiver.getMinVerificationInterval());
        registration.inactivityTimeout(receiver.getInactivityTimeout());
        registration.defaultStreamStatus(receiver.getDefaultStreamStatus());
        registration.verifyStreamAfterCreation(receiver.getVerifyStreamAfterCreation());
        registration.verificationRegardlessOfStatus(receiver.getVerificationRegardlessOfStatus());
        registration.tracePropagation(receiver.getTracePropagation());
        try {
            registration.pushEndpointPatterns(receiver.getPushEndpointUrls());
        }
        catch (IllegalArgumentException ex) {
            throw new InvalidConfigurationPropertyValueException(property + ".push-endpoint-urls",
                    shown(receiver.getPushEndpointUrls()), ex.getMessage());
        }
        return SsfReceiverSettings.builder(registration.build())
            .accessToken(receiver.getAccessToken())
            .clientId(receiver.getClientId())
            .clientOfAnotherAuthorizationServer(receiver.isClientOfAnotherIssuer());
    }

    /**
     * A value of the configuration as a message may have it: a URL, or several, without
     * query, fragment and user information, which may hold a secret.
     */
    static Object shown(Object value) {
        if (value instanceof Collection<?> values) {
            return values.stream().map(SsfTransmitterAutoConfiguration::shown).toList();
        }
        return (value != null) ? SsfUris.forMessage(String.valueOf(value)) : null;
    }

    /**
     * The issuer that was refused is the one the exception has. A receiver that names a
     * client registration and no issuer has it from the provider of that registration,
     * which is said then: the property of the receiver that is named is not set.
     */
    private static String whereTheIssuerIsFrom(SsfTransmitterProperties.Receiver receiver,
            SsfReceiverSettingsException ex) {
        if (ex.value() == null || ex.value().equals(receiver.getIssuerUri())) {
            return "";
        }
        return ". It is the issuer-uri of the provider of the client registration " + receiver.getClientRegistration();
    }

    /**
     * What the library refuses of a receiver, said with the name of its property.
     */
    static InvalidConfigurationPropertyValueException invalid(SsfTransmitterProperties properties,
            SsfReceiverSettingsException ex) {
        if (ex.receiver() == null) {
            return new InvalidConfigurationPropertyValueException("easyssf.transmitter.receivers", null,
                    ex.getMessage());
        }
        SsfTransmitterProperties.Receiver receiver = properties.getReceivers().get(ex.receiver());
        SsfTransmitterProperties.Introspection introspection = receiver.getIntrospection();
        String property = "easyssf.transmitter.receivers." + ex.receiver();
        return switch (ex.setting()) {
            case ACCESS -> new InvalidConfigurationPropertyValueException(property + ".access", receiver.getAccess(),
                    ex.getMessage());
            case ACCESS_TOKEN -> new InvalidConfigurationPropertyValueException(property + ".access-token",
                    receiver.isClient() ? receiver.getAccessToken() : "(hidden)", ex.getMessage());
            case CLIENT_ID -> new InvalidConfigurationPropertyValueException(property + ".client-id",
                    receiver.getClientId(), ex.getMessage());
            case PROFILE -> new InvalidConfigurationPropertyValueException(property + ".profile", receiver.getProfile(),
                    ex.getMessage() + ", see easyssf.transmitter.profiles");
            case ISSUER ->
                // not named, or named and no URL of an authorization server
                (ex.value() == null)
                        ? new InvalidConfigurationPropertyValueException(property + ".issuer-uri",
                                shown(receiver.getIssuerUri()),
                                ex.getMessage()
                                        + ": set it, or the issuer-uri of the provider of its client registration")
                        : new InvalidConfigurationPropertyValueException(property + ".issuer-uri", shown(ex.value()),
                                ex.getMessage() + whereTheIssuerIsFrom(receiver, ex));
            case METADATA_URI -> new InvalidConfigurationPropertyValueException(property + ".issuer-uri",
                    shown((ex.value() != null) ? ex.value() : receiver.getIssuerUri()), ex.getMessage()
                            + " (easyssf.transmitter.oauth2.insecure-urls)" + whereTheIssuerIsFrom(receiver, ex));
            case JWK_SET_URI -> new InvalidConfigurationPropertyValueException(property + ".jwk-set-uri",
                    shown(receiver.getJwkSetUri()), ex.getMessage() + " (easyssf.transmitter.oauth2.insecure-urls)");
            case INTROSPECTION, INTROSPECTION_URI -> new InvalidConfigurationPropertyValueException(
                    property + ".introspection.uri", shown(introspection.getUri()), ex.getMessage());
            case INTROSPECTION_CLIENT_ID ->
                new InvalidConfigurationPropertyValueException(property + ".introspection.client-id",
                        introspection.getClientId(), ex.getMessage() + ": name it, or a client-registration");
            // not the value: it is a secret
            case INTROSPECTION_CLIENT_SECRET ->
                (introspection.getClientRegistration() != null && !introspection.getClientRegistration().isBlank())
                        ? new InvalidConfigurationPropertyValueException(
                                property + ".introspection.client-registration", introspection.getClientRegistration(),
                                ex.getMessage())
                        : new InvalidConfigurationPropertyValueException(property + ".introspection.client-secret",
                                null, ex.getMessage());
        };
    }

    /**
     * Checks the receivers of the configuration against the transmitter of the
     * application whatever store there is: a store of the application is not written to,
     * and a receiver that cannot be would go unnoticed there.
     */
    @Bean
    SmartInitializingSingleton ssfReceiverSettingsValidator(SsfTransmitterProperties properties,
            ObjectProvider<SsfTransmitterSettings> settings) {
        return () -> {
            SsfTransmitterSettings transmitter = settings.getIfUnique();
            if (transmitter != null) {
                try {
                    SsfReceiverSettings.validate(transmitter, receiverSettings(properties));
                }
                catch (SsfReceiverSettingsException ex) {
                    throw invalid(properties, ex);
                }
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean
    SsfSetPusher ssfSetPusher() {
        return new JdkSsfSetPusher();
    }

    /**
     * Sets the {@link SsfPushAuthorizer} of the application on every pusher that sends
     * over HTTP, the one above or one the application declares, unless that pusher was
     * given an authorizer of its own. As a post-processor, so that the pusher has it
     * before a transmitter is built with it and pushes what waits.
     */
    @Bean
    static BeanPostProcessor ssfPushAuthorizerPostProcessor(ObjectProvider<SsfPushAuthorizer> authorizer) {
        return new BeanPostProcessor() {

            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof SsfHttpSetPusher pusher && pusher.getAuthorizer() == SsfPushAuthorizer.header()) {
                    authorizer.ifAvailable(pusher::setAuthorizer);
                }
                return bean;
            }

        };
    }

    /**
     * The receivers of {@code easyssf.transmitter.receivers.*}, each with its token.
     */
    @Bean
    @ConditionalOnMissingBean
    SsfReceiverAuthenticator ssfReceiverAuthenticator(SsfTransmitterProperties properties,
            ObjectProvider<SsfTransmitterSettings> settings,
            ObjectProvider<SsfReceiverAuthenticatorContribution> contributions, ListableBeanFactory beanFactory) {
        List<SsfReceiverAuthenticator> receivers = new ArrayList<>(
                receivers(properties, isAuthorizationServer(beanFactory)));
        // the clients of the authorization server the application is, and of others
        contributions.orderedStream().map(SsfReceiverAuthenticatorContribution::authenticator).forEach(receivers::add);
        if (receivers.isEmpty()) {
            logger.warn("No SSF receiver is configured at easyssf.transmitter.receivers and there is no "
                    + "SsfReceiverAuthenticator bean: the stream management API answers every request with 401");
        }
        return ofTheTransmitter(settings, receivers);
    }

    /**
     * Whether the application is a Spring Authorization Server, which may not even be on
     * the class path: it has the clients of one.
     */
    private static boolean isAuthorizationServer(ListableBeanFactory beanFactory) {
        String clients = "org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository";
        ClassLoader classLoader = SsfTransmitterAutoConfiguration.class.getClassLoader();
        return ClassUtils.isPresent(clients, classLoader)
                && beanFactory.getBeanNamesForType(ClassUtils.resolveClassName(clients, classLoader)).length > 0;
    }

    /**
     * The receivers of the properties are the ones of the one transmitter the application
     * has by its settings. Where there is none, or there are several, they are nobody's:
     * a receiver of one tenant must not be one of all.
     */
    static SsfReceiverAuthenticator ofTheTransmitter(ObjectProvider<SsfTransmitterSettings> settings,
            List<SsfReceiverAuthenticator> receivers) {
        SsfTransmitterSettings transmitter = settings.getIfUnique();
        if (transmitter == null) {
            if (!receivers.isEmpty()) {
                logger.warn("The SSF receivers of the configuration are not used: they belong to the transmitter "
                        + "of easyssf.transmitter.issuer, which is not set. An application with several "
                        + "transmitters declares an SsfReceiverAuthenticator that knows the receivers of each");
            }
            return SsfReceiverAuthenticator.anyOf(List.of());
        }
        return SsfReceiverAuthenticator.forIssuer(transmitter.issuer(), SsfReceiverAuthenticator.anyOf(receivers));
    }

    /**
     * The receivers of the properties that have a token, each known by it. A receiver
     * without one is a client: of the authorization server of its {@code issuer-uri} or
     * {@code client-registration}, or of the one this application is, which it has to be
     * then.
     * @param authorizationServer whether the application is an authorization server
     */
    static List<SsfReceiverAuthenticator> receivers(SsfTransmitterProperties properties, boolean authorizationServer) {
        try {
            return SsfReceiverSettings.fixedTokenAuthenticators(receiverSettings(properties), authorizationServer);
        }
        catch (SsfReceiverSettingsException ex) {
            throw invalid(properties, ex);
        }
    }

    // ---- the transmitter configured at easyssf.transmitter.*

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(ISSUER_PROPERTY)
    SsfTransmitterSettings ssfTransmitterSettings(SsfTransmitterProperties properties) {
        SsfTransmitterSettings.Builder settings;
        try {
            settings = SsfTransmitterSettings.builder(properties.getIssuer());
        }
        catch (IllegalArgumentException ex) {
            // not the message of the parser for an issuer that is no URL: it quotes it
            throw new InvalidConfigurationPropertyValueException(ISSUER_PROPERTY, shown(properties.getIssuer()),
                    (ex.getCause() instanceof URISyntaxException) ? "The issuer is no URL" : ex.getMessage());
        }
        if (!properties.getEventsSupported().isEmpty()) {
            settings.eventsSupported(properties.getEventsSupported());
        }
        if (properties.getDeliveryMethods().isEmpty()) {
            throw new InvalidConfigurationPropertyValueException("easyssf.transmitter.delivery-methods", "",
                    "The transmitter needs a delivery method");
        }
        if (properties.getProfiles().isEmpty()) {
            throw new InvalidConfigurationPropertyValueException("easyssf.transmitter.profiles", "",
                    "The transmitter needs a profile");
        }
        try {
            settings.insecurePushEndpointPatterns(properties.getInsecurePushEndpointUrls());
        }
        catch (IllegalArgumentException ex) {
            throw new InvalidConfigurationPropertyValueException("easyssf.transmitter.insecure-push-endpoint-urls",
                    shown(properties.getInsecurePushEndpointUrls()), ex.getMessage());
        }
        if (!properties.getInsecurePushEndpointUrls().isEmpty()) {
            logger.warn(
                    "The SSF transmitter pushes SETs without TLS to " + shown(properties.getInsecurePushEndpointUrls())
                            + " (easyssf.transmitter.insecure-push-endpoint-urls), which is for development only");
        }
        if (!properties.isSubjectManagementEnabled()
                && properties.getDefaultSubjects() != SsfTransmitterProperties.DefaultSubjects.ALL) {
            // not refused: the application may register the subjects of the streams
            // itself
            logger.warn("easyssf.transmitter.subject-management-enabled=false with "
                    + "easyssf.transmitter.default-subjects=none: no receiver can add a subject, so a stream "
                    + "gets events only of the subjects the application registers for it itself, and none "
                    + "until it does");
        }
        return settings.deliveryMethods(properties.getDeliveryMethods())
            .profiles(properties.getProfiles())
            .defaultSubjects(properties.getDefaultSubjects().value())
            .subjectManagementEnabled(properties.isSubjectManagementEnabled())

            .authorizationSchemes(properties.getAuthorizationSchemes())
            .maxPollEvents(properties.getMaxPollEvents())
            .maxSetSize(Math.toIntExact(properties.getMaxSetSize().toBytes()))
            .minVerificationInterval(properties.getMinVerificationInterval())
            .verifyStreamAfterCreation(properties.isVerifyStreamAfterCreation())
            .verifyStreamAfterCreationDelay(properties.getVerifyStreamAfterCreationDelay())
            .streamPerDeliveryMethod(properties.isStreamPerDeliveryMethod())
            .inactivityTimeout(properties.getInactivityTimeout())
            .inactivityAction(properties.getInactivityAction())
            .build();
    }

    @Bean
    @ConditionalOnMissingBean(SsfSetSigner.class)
    @ConditionalOnProperty(ISSUER_PROPERTY)
    NimbusSsfSetSigner ssfSetSigner(SsfTransmitterProperties properties) {
        NimbusSsfSetSigner configured = signer(properties);
        if (configured != null) {
            return configured;
        }
        logger.warn("The SSF transmitter signs with a key generated for this run, as neither "
                + "easyssf.transmitter.signing.jwk-location nor jwk-set-location is set: fine for development, "
                + "but every instance and every start has another key");
        return NimbusSsfSetSigner.generate();
    }

    /**
     * A signer with the key or the keys of the properties.
     * @return the signer, {@code null} if the properties name no key
     */
    static NimbusSsfSetSigner signer(SsfTransmitterProperties properties) {
        Resource key = properties.getSigning().getJwkLocation();
        Resource keys = properties.getSigning().getJwkSetLocation();
        if (key != null && keys != null) {
            throw new InvalidConfigurationPropertyValueException("easyssf.transmitter.signing.jwk-set-location", keys,
                    "Set either jwk-location, for one key, or jwk-set-location, for several, not both");
        }
        if (keys != null) {
            try (InputStream input = keys.getInputStream()) {
                NimbusSsfSetSigner signer = NimbusSsfSetSigner
                    .ofJwkSet(new String(input.readAllBytes(), StandardCharsets.UTF_8));
                logger.info("The SSF transmitter signs with the key " + signer.keyId() + " and publishes "
                        + signer.publishedKeyIds());
                return signer;
            }
            catch (IOException | IllegalArgumentException ex) {
                throw new InvalidConfigurationPropertyValueException("easyssf.transmitter.signing.jwk-set-location",
                        keys, "The signing keys could not be read: " + ex.getMessage());
            }
        }
        return (key != null) ? signer(key) : null;
    }

    /**
     * A signer with the private JWK in the file.
     */
    static NimbusSsfSetSigner signer(Resource location) {
        try (InputStream input = location.getInputStream()) {
            return NimbusSsfSetSigner.ofJwk(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        catch (IOException | IllegalArgumentException ex) {
            throw new InvalidConfigurationPropertyValueException("easyssf.transmitter.signing.jwk-location", location,
                    "The signing key could not be read: " + ex.getMessage());
        }
    }

    /**
     * The transmitter of the settings there are: the ones of the properties, or the
     * {@link SsfTransmitterSettings} bean of the application.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnSingleCandidate(SsfTransmitterSettings.class)
    SsfTransmitter ssfTransmitter(SsfTransmitterSettings settings, SsfSetSigner signer, SsfStreamStore streamStore,
            SsfStreamSubjectStore subjectStore, SsfOutboxStore outboxStore, SsfSetPusher pusher,
            SsfReceiverRegistrationStore receiverRegistrations,
            ObjectProvider<SsfTransmitterMetadataProvider> metadataProvider,
            ObjectProvider<SseTransmitterMetadataProvider> sseMetadataProvider,
            ObjectProvider<SsfPollService> pollService, ObjectProvider<SsfSetFactory> setFactory,
            ObjectProvider<SsfStreamEventFilter> eventFilter, ObjectProvider<SsfSetDelivery> delivery,
            ObjectProvider<SsfOutboxListener> outboxListeners, ObjectProvider<SsfTransmitterLock> lock,
            ObjectProvider<SsfTransmitterMetrics> metrics, ObjectProvider<SsfSubjectMapper> subjectMapper,
            ObjectProvider<SsfSubjectMatcher> subjectMatchers, ObjectProvider<SsfEventMapper> eventMapper,
            ObjectProvider<SsfTransmitterThreads> threads, ObjectProvider<SsfPushEndpointPolicy> pushEndpointPolicy,
            ObjectProvider<SsfSecretStore> secretStore, ObjectProvider<SsfTransmitterObservations> observations,
            ObjectProvider<SsfTransmitterAuthorizer> authorizer, SsfTransmitterProperties properties,
            ObjectProvider<SsfTransmitterCustomizer> customizers) {
        SsfTransmitter.Builder builder = SsfTransmitter.builder(settings, signer)
            .streamStore(streamStore)
            .subjectStore(subjectStore)
            .outboxStore(outboxStore)
            .receiverRegistrationStore(receiverRegistrations)
            .pusher(pusher);
        metadataProvider.ifAvailable(builder::metadataProvider);
        sseMetadataProvider.ifAvailable(builder::sseMetadataProvider);
        pollService.ifAvailable(builder::pollService);
        setFactory.ifAvailable(builder::setFactory);
        eventFilter.ifAvailable(builder::eventFilter);
        delivery.ifAvailable(builder::delivery);
        lock.ifAvailable(builder::lock);
        metrics.ifAvailable(builder::metrics);
        subjectMapper.ifAvailable(builder::subjectMapper);
        // the matchers of the application, and the one the property asks for
        List<SsfSubjectMatcher> matchers = new ArrayList<>(subjectMatchers.orderedStream().toList());
        if (properties.isMatchSubjectsByOrigin()) {
            matchers.add(SsfSubjectMatcher.uriOrigin());
        }
        if (!matchers.isEmpty()) {
            builder.subjectMatcher(SsfSubjectMatcher.anyOf(matchers));
        }
        eventMapper.ifAvailable(builder::eventMapper);
        // the policy of the application, or the rules of the library; the property
        // adds to either
        SsfPushEndpointPolicy policy = pushEndpointPolicy.getIfAvailable(SsfPushEndpointPolicy::standard);
        builder.pushEndpointPolicy(properties.isPublicPushEndpointsOnly()
                ? policy.and(SsfPushEndpointPolicy.publicAddressesOnly()) : policy);
        secretStore.ifAvailable(builder::secretStore);
        observations.ifAvailable(builder::observations);
        authorizer.ifAvailable(builder::authorizer);
        threads.ifAvailable(builder::threads);
        if (ClassUtils.isPresent("org.springframework.transaction.support.TransactionSynchronizationManager",
                SsfTransmitterAutoConfiguration.class.getClassLoader())) {
            // a SET published in a transaction is pushed when the transaction committed
            builder.afterCommit(AfterCommit.executor());
        }
        builder.pushSettings(properties.getOutbox().toPushSettings());
        builder.pollSettings(properties.getOutbox().toPollSettings());
        SsfOutboxListener[] listeners = outboxListeners.orderedStream().toArray(SsfOutboxListener[]::new);
        if (listeners.length > 0) {
            builder.outboxListener(SsfOutboxListener.composite(listeners));
        }
        customizers.orderedStream().forEach((customizer) -> customizer.customize(builder));
        logger.info("SSF transmitter " + SsfUris.forMessage(settings.issuer()) + " delivers by "
                + settings.deliveryMethods());
        return builder.build();
    }

    // ---- all transmitters

    /**
     * Every {@link SsfTransmitter} bean, to find by its issuer; further ones are
     * registered while the application runs.
     */
    @Bean
    @ConditionalOnMissingBean(SsfTransmitterResolver.class)
    SsfTransmitters ssfTransmitterRegistry(ObjectProvider<SsfTransmitter> transmitters) {
        SsfTransmitters registry = new SsfTransmitters();
        transmitters.orderedStream().forEach(registry::register);
        return registry;
    }

    @Bean
    @ConditionalOnMissingBean
    SsfTransmitterEndpoints ssfTransmitterEndpoints(SsfTransmitterResolver transmitters,
            SsfReceiverAuthenticator authenticator, SsfTransmitterProperties properties) {
        SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(transmitters, authenticator);
        endpoints.setDefaultMaxRequestSize(Math.toIntExact(properties.getEndpoints().getMaxRequestSize().toBytes()));
        return endpoints;
    }

    /**
     * Apart from the configuration, so that the classes of Spring's transaction support
     * are loaded only where they are there.
     */
    private static final class AfterCommit {

        static Executor executor() {
            return new SsfAfterCommitExecutor();
        }

    }

}
