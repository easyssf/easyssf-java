package org.easyssf.transmitter;

import java.net.URI;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

import org.easyssf.core.SsfProfile;
import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.core.scim.SsfScimEvent;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.delivery.SsfEventDispatcher;
import org.easyssf.transmitter.delivery.SsfSetDelivery;
import org.easyssf.transmitter.delivery.poll.DefaultSsfPollService;
import org.easyssf.transmitter.delivery.poll.SsfPollService;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.metadata.DefaultSsfTransmitterMetadataProvider;
import org.easyssf.transmitter.metadata.SseDefaultTransmitterMetadataProvider;
import org.easyssf.transmitter.metadata.SseTransmitterMetadataProvider;
import org.easyssf.transmitter.metadata.SsfTransmitterMetadataProvider;
import org.easyssf.transmitter.metrics.SsfTransmitterMetrics;
import org.easyssf.transmitter.observation.SsfTransmitterObservations;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxAdministration;
import org.easyssf.transmitter.outbox.SsfOutboxListener;
import org.easyssf.transmitter.outbox.SsfOutboxSettings;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.SsfSetFactory;
import org.easyssf.transmitter.set.SsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.DefaultSsfStreamService;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.InMemorySsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfEventMapper;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfPushEndpointPolicy;
import org.easyssf.transmitter.stream.SsfSecretStore;
import org.easyssf.transmitter.stream.SsfStreamAdministrationService;
import org.easyssf.transmitter.stream.SsfStreamEventFilter;
import org.easyssf.transmitter.stream.SsfStreamManagementService;
import org.easyssf.transmitter.stream.SsfStreamReaderService;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfSubjectMapper;
import org.easyssf.transmitter.stream.SsfSubjectMatcher;
import org.easyssf.transmitter.thread.SsfTransmitterThreads;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A minimal SSF transmitter (SSF 1.0): an application {@link #publish publishes} security
 * events, receivers manage their stream (section 8.1) and get the events as signed SETs,
 * polled (RFC 8936) or pushed (RFC 8935).
 *
 * <p>
 * The methods that take a {@code receiver} are the operations of the stream management
 * API without HTTP; {@code SsfTransmitterEndpoints} maps requests onto them and says
 * where the endpoints are. A receiver has one stream, a second one is refused. Streams
 * and the SETs that wait for delivery are kept in memory unless the {@link Builder
 * builder} is given other stores and another outbox.
 *
 * <p>
 * A transmitter is one issuer. An application with tenants has one per tenant, see
 * {@link org.easyssf.transmitter.registry.SsfTransmitters SsfTransmitters}; they may
 * share their store, outbox and pusher, as everything a transmitter keeps there is kept
 * for its issuer.
 */
public class SsfTransmitter implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(SsfTransmitter.class);

    private final SsfTransmitterSettings settings;

    private final SsfSetSigner signer;

    private final SsfTransmitterMetadataProvider metadataProvider;

    private final SsfEventDispatcher dispatcher;

    /** whether the dispatcher was made by the builder and is closed with this */
    private final boolean ownsDispatcher;

    private final DefaultSsfStreamService streamService;

    private final SsfReceiverRegistrationStore receiverRegistrations;

    private final SsfPollService pollService;

    private final SseTransmitterMetadataProvider sseMetadataProvider;

    private final SsfTransmitterMetrics metrics;

    private final SsfOutboxAdministration outboxAdministration;

    private final SsfStreamAdministrationService streamAdministration;

    /**
     * Looks for streams whose receiver went quiet, {@code null} as long as no receiver
     * has an inactivity timeout; started when one has, under {@link #inactivityCheckLock}
     */
    private volatile Thread inactivityCheck;

    private final ReentrantLock inactivityCheckLock = new ReentrantLock();

    private final SsfTransmitterThreads threads;

    private volatile boolean closed;

    private SsfTransmitter(Builder builder, SsfEventDispatcher dispatcher, boolean ownsDispatcher) {
        this.settings = builder.settings;
        this.signer = builder.signer;
        this.metadataProvider = builder.metadataProvider;
        this.dispatcher = dispatcher;
        this.ownsDispatcher = ownsDispatcher;
        this.receiverRegistrations = builder.receiverRegistrationStore;
        this.sseMetadataProvider = (builder.sseMetadataProvider != null) ? builder.sseMetadataProvider
                : new SseDefaultTransmitterMetadataProvider(this.metadataProvider);
        this.streamService = DefaultSsfStreamService.builder(this.settings, this.dispatcher)
            .streamStore(builder.streamStore)
            .subjectStore(builder.subjectStore)
            .receiverRegistrationStore(this.receiverRegistrations)
            .pollEndpoint((streamId) -> this.metadataProvider.getPollEndpoint(this.settings, streamId))
            .clock(builder.clock)
            .verificationListener(builder.verificationListener)
            .pushEndpointPolicy(builder.pushEndpointPolicy)
            .secretStore(builder.secretStore)
            .inactivityTimeoutSeen(this::startInactivityCheck)
            .lock((builder.lock != null) ? builder.lock : SsfTransmitterLock.local())
            .metrics(builder.metrics)
            .subjectMapper(builder.subjectMapper)
            .build();
        this.pollService = (builder.pollService != null) ? builder.pollService
                : new DefaultSsfPollService(this.settings, this.streamService, builder.outboxStore, builder.metrics,
                        statusIndependentEventTypes(this.settings, this.receiverRegistrations),
                        (builder.outboxListener != null) ? builder.outboxListener : SsfOutboxListener.NOOP);
        this.metrics = builder.metrics;
        this.threads = builder.threads;
        // for all receivers, or for one that is registered with a timeout of its own;
        // a receiver that is registered later starts the check when its stream is used
        Stream
            .concat(Stream.ofNullable(this.settings.inactivityTimeout()),
                    this.receiverRegistrations.findAll(this.settings.issuer())
                        .stream()
                        .flatMap((registration) -> registration.inactivityTimeout().stream())
                        .filter((timeout) -> !timeout.isZero()))
            .min(Duration::compareTo)
            .ifPresent(this::startInactivityCheck);
        this.outboxAdministration = new SsfOutboxAdministration(builder.outboxStore, this.settings.issuer(),
                this.dispatcher::wake, builder.authorizer);
        this.streamAdministration = SsfStreamAdministrationService.authorized(this.streamService,
                this.settings.issuer(), builder.authorizer);
        this.metrics.transmitterStarted(this.settings.issuer(), builder.outboxStore);
        if (ownsDispatcher) {
            // what a node that stopped in the middle of a publication left
            this.dispatcher.reconcileStreams();
        }
    }

    /**
     * Starts a transmitter. What the builder is not given keeps streams, subjects and
     * SETs in memory and pushes with the HTTP client of the JDK.
     * @param settings what makes this transmitter differ from another: its issuer, the
     * events it supports, ...
     * @param signer signs the SETs
     */
    public static Builder builder(SsfTransmitterSettings settings, SsfSetSigner signer) {
        SsfAssert.notNull(settings, "settings must not be null");
        SsfAssert.notNull(signer, "signer must not be null");
        return new Builder(settings, signer);
    }

    /**
     * The settings of this transmitter.
     */
    public SsfTransmitterSettings getSettings() {
        return this.settings;
    }

    public String getIssuer() {
        return this.settings.issuer();
    }

    /**
     * The transmitter configuration metadata (SSF 1.0, section 7.1), published at
     * {@code /.well-known/ssf-configuration} followed by the path of the issuer.
     */
    public SsfTransmitterMetadata metadata() {
        return this.metadataProvider.getMetadata(this.settings);
    }

    /**
     * The transmitter metadata of the legacy profile, published at
     * {@code /.well-known/sse-configuration} followed by the path of the issuer.
     * @return its members, empty if this transmitter does not speak
     * {@link SsfProfile#SSE_CAEP}
     */
    public Optional<Map<String, Object>> sseMetadata() {
        return this.settings.profiles().contains(SsfProfile.SSE_CAEP)
                ? Optional.of(this.sseMetadataProvider.getMetadata(this.settings)) : Optional.empty();
    }

    /**
     * @return what changes the streams of this transmitter: create, update, replace and
     * delete, status, subjects and verification
     */
    public SsfStreamManagementService streamManagementService() {
        return this.streamService;
    }

    /**
     * @return what the application itself does with the streams of this transmitter: look
     * at all of them, pause, disable, enable and delete one, which the receiver is told
     * with a stream updated event. Whether the caller may is asked of the
     * {@link SsfTransmitterAuthorizer} of this transmitter
     */
    public SsfStreamAdministrationService streamAdministrationService() {
        return this.streamAdministration;
    }

    /**
     * @return what waits in the outbox of this transmitter and what became of it, for
     * whoever operates it: counts, the SETs that were given up, and trying them again.
     * Whether the caller may is asked of the {@link SsfTransmitterAuthorizer} of this
     * transmitter
     */
    public SsfOutboxAdministration outboxAdministration() {
        return this.outboxAdministration;
    }

    /**
     * @return what reads the streams of this transmitter: configuration and status
     */
    public SsfStreamReaderService streamReaderService() {
        return this.streamService;
    }

    /**
     * What this transmitter knows of a receiver apart from its streams: what it may have,
     * and what the application keeps with it. For whatever decides about a receiver, a
     * {@link SsfStreamEventFilter} for example, which finds the receiver of a stream with
     * {@link SsfEventStream#receiver()}.
     * @param receiver the name of the receiver
     * @return its registration, empty for a receiver that is not registered
     */
    public Optional<SsfReceiverRegistration> receiverRegistration(String receiver) {
        return this.receiverRegistrations.findByName(this.settings.issuer(), receiver);
    }

    /**
     * The JWK Set receivers verify the SETs with.
     */
    public Map<String, Object> jwkSet() {
        return this.signer.jwkSet();
    }

    /**
     * @return what answers the poll requests of the receivers of this transmitter (RFC
     * 8936)
     */
    public SsfPollService pollService() {
        return this.pollService;
    }

    /**
     * Publishes an event of any family: a CAEP or a RISC event, a
     * {@link org.easyssf.core.event.SsfGenericEvent} for a type of the application, or an
     * event type of its own that implements {@link SsfEvent}.
     * @param event the event
     * @param subject whom or what the event is about
     * @return the {@code jti}s of the SETs that were queued, one for each stream that
     * gets the event
     * @see #publish(String, SsfSubject, Map)
     */
    public List<String> publish(SsfEvent event, SsfSubject subject) {
        SsfAssert.notNull(event, "event must not be null");
        return publish(event.eventType(), subject, event.payload());
    }

    /**
     * Publishes a SCIM event (RFC 9967); its subject is the SCIM subject of the event.
     * @see #publish(String, SsfSubject, Map)
     */
    public List<String> publish(SsfScimEvent event) {
        return publish(event.eventType(), subjectOf(event), event.payload());
    }

    /**
     * Publishes an event: the {@link SsfEventDispatcher} gets it to every stream it is
     * for, as a SET of its own with the audience of the stream and a common {@code txn}.
     * A paused stream keeps it for later, a disabled one does not get it.
     * @param eventType the event type (alias or URI)
     * @param subject the subject of the event
     * @param payload the event payload, may be {@code null}
     * @return the {@code jti}s of the SETs that were queued, empty if no stream wants the
     * event
     */
    public List<String> publish(String eventType, SsfSubject subject, Map<String, Object> payload) {
        return this.dispatcher.dispatch(eventType, subject, payload);
    }

    /**
     * Publishes an event that may be published more than once: by a handler that is
     * called again for what it handled, a job that is run again, an application that
     * passes on the events it receives. The key names what happened, and an event that is
     * published again under its key is the same SET for every stream, with the same
     * {@code jti}: the outbox takes it once for as long as it keeps the entry (an hour
     * after delivery by default), and after that the receiver knows the {@code jti}.
     *
     * <p>
     * The key is the application's: an identifier of what happened that is the same every
     * time. A handler of a receiver that passes on what it received takes
     * {@code SsfEventContext.idempotencyKey()}, the issuer and {@code jti} of the SET it
     * handles. The same key with another event type is another event; two events of one
     * type under one key are one, so what publishes several of them for one cause adds to
     * the key what tells them apart.
     * @param event the event
     * @param subject whom or what the event is about
     * @param idempotencyKey names the event for this transmitter
     * @return the {@code jti}s of the SETs of the event, the same as the first time
     */
    public List<String> publish(SsfEvent event, SsfSubject subject, String idempotencyKey) {
        SsfAssert.notNull(event, "event must not be null");
        return publish(event.eventType(), subject, event.payload(), idempotencyKey);
    }

    /**
     * Publishes a SCIM event (RFC 9967) that may be published more than once.
     * @see #publish(SsfEvent, SsfSubject, String)
     */
    public List<String> publish(SsfScimEvent event, String idempotencyKey) {
        return publish(event.eventType(), subjectOf(event), event.payload(), idempotencyKey);
    }

    /**
     * The subject a SCIM event is published about: its SCIM subject. An event has none
     * when the SET it was read from named its subject in another format than
     * {@code scim}, an opaque identifier or an email address for example; such an event
     * is published with {@link #publish(SsfEvent, SsfSubject)}, which is told the
     * subject.
     */
    private static SsfSubject subjectOf(SsfScimEvent event) {
        SsfAssert.notNull(event, "event must not be null");
        SsfAssert.isTrue(event.subject() != null && event.subject().claims() != null,
                "the SCIM event has no SCIM subject: publish it with publish(event, subject)");
        SsfSubject subject = SsfSubject.from(event.subject().claims());
        SsfAssert.isTrue(subject != null && !subject.isEmpty(),
                "the SCIM subject of the event is empty: publish it with publish(event, subject)");
        return subject;
    }

    /**
     * Publishes an event that may be published more than once.
     * @param eventType the event type (alias or URI)
     * @param subject the subject of the event
     * @param payload the event payload, may be {@code null}
     * @param idempotencyKey names the event for this transmitter
     * @return the {@code jti}s of the SETs of the event, the same as the first time
     * @see #publish(SsfEvent, SsfSubject, String)
     */
    public List<String> publish(String eventType, SsfSubject subject, Map<String, Object> payload,
            String idempotencyKey) {
        SsfAssert.hasText(idempotencyKey, "idempotencyKey must not be empty");
        return this.dispatcher.dispatch(eventType, subject, payload, idempotencyKey);
    }

    /**
     * Publishes an event with what its {@link SsfPublication} says besides the event and
     * its subject: under an idempotency key, with a {@code txn} of the application, or
     * both.
     * @return the {@code jti}s of the SETs of the event, one for each stream that gets it
     * @see #publish(String, SsfSubject, Map)
     * @see #publish(SsfEvent, SsfSubject, String)
     */
    public List<String> publish(SsfPublication publication) {
        SsfAssert.notNull(publication, "publication must not be null");
        return this.dispatcher.dispatch(publication.eventType(), publication.subject(), publication.payload(),
                publication.idempotencyKey(), publication.transactionId());
    }

    /**
     * Stops pushing. What waits for delivery stays in the outbox.
     */
    @Override
    public void close() {
        if (this.ownsDispatcher) {
            this.dispatcher.close();
        }
        this.metrics.transmitterStopped(this.settings.issuer());
        this.inactivityCheckLock.lock();
        try {
            this.closed = true;
            if (this.inactivityCheck != null) {
                this.inactivityCheck.interrupt();
            }
        }
        finally {
            this.inactivityCheckLock.unlock();
        }
    }

    /**
     * Looks for streams whose receiver went quiet, every tenth of the inactivity timeout
     * and once a minute at least; nothing for a transmitter without a timeout. On a
     * thread of its own, a virtual one by default, which ends when the transmitter is
     * closed.
     */
    private void startInactivityCheck(Duration timeout) {
        if (this.inactivityCheck != null) {
            return;
        }
        this.inactivityCheckLock.lock();
        try {
            if (this.inactivityCheck != null || this.closed) {
                return;
            }
            Duration tenth = timeout.dividedBy(10);
            Duration interval = (tenth.compareTo(Duration.ofMinutes(1)) > 0) ? Duration.ofMinutes(1)
                    : (tenth.compareTo(Duration.ofSeconds(1)) < 0) ? Duration.ofSeconds(1) : tenth;
            Thread check = this.threads.inactivityCheck(this.settings.issuer()).newThread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        Thread.sleep(interval);
                        this.streamService.expireInactiveStreams();
                    }
                    catch (InterruptedException ex) {
                        return;
                    }
                    catch (RuntimeException ex) {
                        logger.warn("Could not look for inactive streams of " + this.settings.issuer(), ex);
                    }
                }
            });
            this.inactivityCheck = check;
            check.start();
        }
        finally {
            this.inactivityCheckLock.unlock();
        }
    }

    /**
     * What the policy says of the endpoint of a stream right before a push, with the
     * registration of the receiver as it is then.
     */
    private static Function<SsfEventStream, Optional<String>> pushEndpointRefusal(SsfTransmitterSettings settings,
            SsfReceiverRegistrationStore receiverRegistrations, SsfPushEndpointPolicy policy) {
        return (stream) -> {
            URI endpointUrl = stream.configuration().deliveryEndpointUrl();
            if (endpointUrl == null) {
                return Optional.empty();
            }
            return policy.refusal(endpointUrl, new SsfPushEndpointPolicy.Context(settings, stream.receiver(),
                    receiverRegistrations.findByName(settings.issuer(), stream.receiver())));
        };
    }

    /**
     * The event types a stream gets whatever its status: the stream updated event, and a
     * verification event where the registration of its receiver says so.
     */
    private static Function<SsfEventStream, Set<String>> statusIndependentEventTypes(SsfTransmitterSettings settings,
            SsfReceiverRegistrationStore receiverRegistrations) {
        return (stream) -> SsfTransmitterSettings
            .statusIndependentEventTypes(receiverRegistrations.findByName(settings.issuer(), stream.receiver())
                .flatMap(SsfReceiverRegistration::verificationRegardlessOfStatus)
                .orElse(false));
    }

    /**
     * Builds an {@link SsfTransmitter} from its settings, its signer and what it works
     * with. Several transmitters, one per tenant, may be given the same stores, outbox,
     * pusher and executor.
     */
    public static final class Builder {

        private final SsfTransmitterSettings settings;

        private final SsfSetSigner signer;

        private SsfTransmitterMetadataProvider metadataProvider = new DefaultSsfTransmitterMetadataProvider();

        private SsfStreamStore streamStore = new InMemorySsfStreamStore();

        private SsfStreamSubjectStore subjectStore = new InMemorySsfStreamSubjectStore();

        private SsfReceiverRegistrationStore receiverRegistrationStore = new InMemorySsfReceiverRegistrationStore();

        private SseTransmitterMetadataProvider sseMetadataProvider;

        private SsfPollService pollService;

        private SsfOutboxStore outboxStore;

        private SsfSetDelivery delivery;

        private SsfOutboxSettings pushSettings;

        private SsfOutboxSettings pollSettings;

        private SsfOutboxListener outboxListener;

        private SsfTransmitterLock lock;

        private Executor afterCommit;

        private SsfTransmitterMetrics metrics = SsfTransmitterMetrics.NOOP;

        private SsfSubjectMapper subjectMapper = SsfSubjectMapper.IDENTITY;

        private SsfSubjectMatcher subjectMatcher = SsfSubjectMatcher.EXACT;

        private SsfEventMapper eventMapper = SsfEventMapper.IDENTITY;

        private SsfSetPusher pusher;

        private SsfSetFactory setFactory = new SsfSetFactory();

        private Executor pushExecutor;

        private SsfTransmitterThreads threads = SsfTransmitterThreads.DEFAULTS;

        private InstantSource clock = InstantSource.system();

        private SsfPushEndpointPolicy pushEndpointPolicy = SsfPushEndpointPolicy.standard();

        private SsfSecretStore secretStore = SsfSecretStore.plain();

        private SsfTransmitterAuthorizer authorizer = SsfTransmitterAuthorizer.ALLOW_ALL;

        private SsfTransmitterObservations observations = SsfTransmitterObservations.NOOP;

        private Consumer<SsfEventStream> verificationListener = (stream) -> {
        };

        private SsfStreamEventFilter eventFilter = SsfStreamEventFilter.ACCEPT_ALL;

        private SsfEventDispatcher dispatcher;

        private Builder(SsfTransmitterSettings settings, SsfSetSigner signer) {
            this.settings = settings;
            this.signer = signer;
        }

        /**
         * @param metadataProvider makes the metadata out of the settings and says where
         * the endpoints are; by default at the paths of {@code SsfTransmitterEndpoints}
         */
        public Builder metadataProvider(SsfTransmitterMetadataProvider metadataProvider) {
            SsfAssert.notNull(metadataProvider, "metadataProvider must not be null");
            this.metadataProvider = metadataProvider;
            return this;
        }

        /**
         * @param streamStore where the streams are kept, in memory by default
         */
        public Builder streamStore(SsfStreamStore streamStore) {
            SsfAssert.notNull(streamStore, "streamStore must not be null");
            this.streamStore = streamStore;
            return this;
        }

        /**
         * @param subjectStore where it is kept which stream follows which subject, in
         * memory by default
         */
        public Builder subjectStore(SsfStreamSubjectStore subjectStore) {
            SsfAssert.notNull(subjectStore, "subjectStore must not be null");
            this.subjectStore = subjectStore;
            return this;
        }

        /**
         * @param pollService answers the poll requests of receivers. By default they are
         * answered at once from the outbox of the builder; another one has to be given
         * that outbox and what finds the streams itself
         */
        public Builder pollService(SsfPollService pollService) {
            SsfAssert.notNull(pollService, "pollService must not be null");
            this.pollService = pollService;
            return this;
        }

        /**
         * @param sseMetadataProvider makes the transmitter metadata of the legacy
         * profile; by default it is derived from the metadata of SSF 1.0
         */
        public Builder sseMetadataProvider(SseTransmitterMetadataProvider sseMetadataProvider) {
            SsfAssert.notNull(sseMetadataProvider, "sseMetadataProvider must not be null");
            this.sseMetadataProvider = sseMetadataProvider;
            return this;
        }

        /**
         * @param receiverRegistrationStore where the registrations of receivers are kept,
         * which say what a receiver may have; transmitters may share one. Without it no
         * receiver is registered, and every one gets what the transmitter offers
         */
        public Builder receiverRegistrationStore(SsfReceiverRegistrationStore receiverRegistrationStore) {
            SsfAssert.notNull(receiverRegistrationStore, "receiverRegistrationStore must not be null");
            this.receiverRegistrationStore = receiverRegistrationStore;
            return this;
        }

        /**
         * @param outboxStore the outbox: where the SETs wait until they were pushed or
         * fetched, in memory by default. One on a database makes the SETs survive the
         * process and, queued in the transaction of what caused them, a transactional
         * outbox
         */
        public Builder outboxStore(SsfOutboxStore outboxStore) {
            SsfAssert.notNull(outboxStore, "outboxStore must not be null");
            this.outboxStore = outboxStore;
            return this;
        }

        /**
         * @param pushSettings how pushed SETs are drained from the outbox: how often and
         * after what time a failed push is tried again, how long SETs may wait and are
         * kept. {@code SsfOutboxSettings.builder(SsfOutboxKinds.PUSH)} starts from the
         * defaults
         */
        public Builder pushSettings(SsfOutboxSettings pushSettings) {
            SsfAssert.notNull(pushSettings, "pushSettings must not be null");
            this.pushSettings = pushSettings;
            return this;
        }

        /**
         * @param pollSettings how long SETs wait in the outbox for their receiver to
         * fetch them, and how long they are kept after that.
         * {@code SsfOutboxSettings.builder(SsfOutboxKinds.POLL)} starts from the defaults
         * of a drainer, which are those of pushed SETs
         */
        public Builder pollSettings(SsfOutboxSettings pollSettings) {
            SsfAssert.notNull(pollSettings, "pollSettings must not be null");
            this.pollSettings = pollSettings;
            return this;
        }

        /**
         * @param outboxListener is told what was delivered, tried again, put off and
         * given up: for metrics, and an alarm about SETs that did not arrive
         */
        public Builder outboxListener(SsfOutboxListener outboxListener) {
            SsfAssert.notNull(outboxListener, "outboxListener must not be null");
            this.outboxListener = outboxListener;
            return this;
        }

        /**
         * @param subjectMatcher says which subjects a receiver may have added to or
         * removed from its stream that stand for the subject of an event besides itself,
         * {@link SsfSubjectMatcher#uriOrigin()} for a trust domain and its workloads;
         * none by default, which is the subject matching of SSF 1.0, section 8.1.3.1
         */
        public Builder subjectMatcher(SsfSubjectMatcher subjectMatcher) {
            SsfAssert.notNull(subjectMatcher, "subjectMatcher must not be null");
            this.subjectMatcher = subjectMatcher;
            return this;
        }

        /**
         * @param subjectMapper says how each receiver knows a subject: the subject
         * identifier of the SET it gets for an event, and which subject of the
         * application a receiver means when it adds one to its stream. For pairwise
         * identifiers and the like; by default every receiver gets the subject as it was
         * published. A dispatcher that is given has a mapper of its own
         */
        public Builder subjectMapper(SsfSubjectMapper subjectMapper) {
            SsfAssert.notNull(subjectMapper, "subjectMapper must not be null");
            this.subjectMapper = subjectMapper;
            return this;
        }

        /**
         * @param eventMapper says what the payload of an event is for each receiver: a
         * member that names a subject as that receiver knows it, with
         * {@link org.easyssf.transmitter.stream.SsfEventMappingContext#toReceiver}, or a
         * member one receiver gets and another does not. By default every receiver gets
         * the payload as it was published. A dispatcher that is given has a mapper of its
         * own
         */
        public Builder eventMapper(SsfEventMapper eventMapper) {
            SsfAssert.notNull(eventMapper, "eventMapper must not be null");
            this.eventMapper = eventMapper;
            return this;
        }

        /**
         * @param metrics is told what the transmitter does, to count and time it; see
         * {@link org.easyssf.transmitter.metrics.MicrometerSsfTransmitterMetrics}. A
         * dispatcher that is given has metrics of its own
         */
        public Builder metrics(SsfTransmitterMetrics metrics) {
            SsfAssert.notNull(metrics, "metrics must not be null");
            this.metrics = metrics;
            return this;
        }

        /**
         * @param afterCommit runs a task when the transaction of the calling thread has
         * committed, and at once if there is none; nothing if it is rolled back. Give it
         * with an outbox that queues in the transaction of the application: a SET
         * published in a transaction is then pushed right after the commit, not with the
         * next look through the outbox, and its stream is looked at again then: a stream
         * whose status changes while such a transaction is open would otherwise keep the
         * SET waiting as the stream was
         */
        public Builder afterCommit(Executor afterCommit) {
            SsfAssert.notNull(afterCommit, "afterCommit must not be null");
            this.afterCommit = afterCommit;
            return this;
        }

        /**
         * @param lock what only one instance of the application may do at a time is done
         * under it: claiming entries of the outbox, and changing streams, so that the
         * rules across the streams of a receiver hold. The default knows this process
         * only; streams and an outbox in a database that several instances share need a
         * lock they share
         */
        public Builder lock(SsfTransmitterLock lock) {
            SsfAssert.notNull(lock, "lock must not be null");
            this.lock = lock;
            return this;
        }

        /**
         * @param delivery sees that the signed SETs reach their receivers, in place of
         * the outbox: a topic of the application's messaging for example. The pusher and
         * push executor of this builder are not used then, and the delivery is the
         * caller's and not closed with the transmitter. The poll endpoint still answers
         * from the outbox, so a delivery that takes the SETs of polled streams too comes
         * with a {@link #pollService(SsfPollService) poll service} of its own;
         * {@link SsfSetDelivery#routing(SsfSetDelivery, SsfSetDelivery)} replaces the
         * delivery of pushed streams only.
         */
        public Builder delivery(SsfSetDelivery delivery) {
            SsfAssert.notNull(delivery, "delivery must not be null");
            this.delivery = delivery;
            return this;
        }

        /**
         * @param pusher what pushes SETs to receivers. The default trusts the certificate
         * authorities of the JDK.
         */
        public Builder pusher(SsfSetPusher pusher) {
            SsfAssert.notNull(pusher, "pusher must not be null");
            this.pusher = pusher;
            return this;
        }

        /**
         * @param setFactory builds the claims of the SETs
         */
        public Builder setFactory(SsfSetFactory setFactory) {
            SsfAssert.notNull(setFactory, "setFactory must not be null");
            this.setFactory = setFactory;
            return this;
        }

        /**
         * @param pushExecutor the executor SETs are pushed on, one virtual thread per
         * task by default. An executor that is given is not closed with the transmitter.
         */
        public Builder pushExecutor(Executor pushExecutor) {
            SsfAssert.notNull(pushExecutor, "pushExecutor must not be null");
            this.pushExecutor = pushExecutor;
            return this;
        }

        /**
         * @param threads where the threads the transmitter starts come from: the timers
         * and the ticks of its outbox, its deliveries, and the check for streams that
         * went quiet. Virtual threads by default; for an application that names or
         * manages its threads. A dispatcher that is given has threads of its own
         */
        public Builder threads(SsfTransmitterThreads threads) {
            SsfAssert.notNull(threads, "threads must not be null");
            this.threads = threads;
            return this;
        }

        /**
         * @param clock the clock the transmitter notes at a stream when it was created
         * and changed
         */
        public Builder clock(InstantSource clock) {
            SsfAssert.notNull(clock, "clock must not be null");
            this.clock = clock;
            return this;
        }

        /**
         * @param observations is told of every publication, of the SETs queued for it and
         * of their pushes, so that a tracer can follow an event through the transmitter.
         * Nothing by default;
         * {@link org.easyssf.transmitter.observation.MicrometerSsfTransmitterObservations}
         * for the Observation API of Micrometer
         */
        public Builder observations(SsfTransmitterObservations observations) {
            SsfAssert.notNull(observations, "observations must not be null");
            this.observations = observations;
            return this;
        }

        /**
         * @param authorizer says whether whoever calls may do what the application
         * operates the transmitter with, see
         * {@link SsfTransmitter#streamAdministrationService()} and
         * {@link SsfTransmitter#outboxAdministration()}; everything is allowed by default
         */
        public Builder authorizer(SsfTransmitterAuthorizer authorizer) {
            SsfAssert.notNull(authorizer, "authorizer must not be null");
            this.authorizer = authorizer;
            return this;
        }

        /**
         * @param secretStore where the {@code authorization_header} a receiver wants on
         * its pushes is kept. By default with the stream, in clear text
         * ({@link SsfSecretStore#plain()}); a store of the application keeps it in a
         * vault and leaves a reference with the stream
         */
        public Builder secretStore(SsfSecretStore secretStore) {
            SsfAssert.notNull(secretStore, "secretStore must not be null");
            this.secretStore = secretStore;
            return this;
        }

        /**
         * @param pushEndpointPolicy says whether the transmitter pushes to the URL a
         * receiver names for its stream, {@link SsfPushEndpointPolicy#standard()} by
         * default. A policy of the application that is to keep the rules of the library
         * is {@code SsfPushEndpointPolicy.standard().and(...)}
         */
        public Builder pushEndpointPolicy(SsfPushEndpointPolicy pushEndpointPolicy) {
            SsfAssert.notNull(pushEndpointPolicy, "pushEndpointPolicy must not be null");
            this.pushEndpointPolicy = pushEndpointPolicy;
            return this;
        }

        /**
         * @param verificationListener what is told when a receiver asked for a
         * verification event, after the event was queued
         */
        public Builder verificationListener(Consumer<SsfEventStream> verificationListener) {
            SsfAssert.notNull(verificationListener, "verificationListener must not be null");
            this.verificationListener = verificationListener;
            return this;
        }

        /**
         * @param eventFilter decides whether an event about a subject is one for a stream
         * at all, whatever its receiver registered: the place for what the application
         * knows about who may learn of whom. By default every event is.
         */
        public Builder eventFilter(SsfStreamEventFilter eventFilter) {
            SsfAssert.notNull(eventFilter, "eventFilter must not be null");
            this.eventFilter = eventFilter;
            return this;
        }

        /**
         * @param dispatcher gets the events of this transmitter to its streams, in place
         * of the one the builder makes. It has to be for the issuer of the settings and
         * work on the stream store, subject store and outbox this builder is given; the
         * pusher, push executor, SET factory and event filter of this builder are not
         * used then, the dispatcher has its own. It is the caller's and not closed with
         * the transmitter.
         */
        public Builder dispatcher(SsfEventDispatcher dispatcher) {
            SsfAssert.notNull(dispatcher, "dispatcher must not be null");
            this.dispatcher = dispatcher;
            return this;
        }

        public SsfTransmitter build() {
            if (this.outboxStore == null) {
                this.outboxStore = new InMemorySsfOutboxStore(this.clock);
            }
            if (this.dispatcher != null) {
                return new SsfTransmitter(this, this.dispatcher, false);
            }
            SsfEventDispatcher.Builder dispatcher = SsfEventDispatcher.builder(this.settings.issuer(), this.signer)
                .registeredSubjectsOnly(this.settings.deliversRegisteredSubjectsOnly())
                .subjectMatcher(this.subjectMatcher)
                .statusIndependentEventTypes(statusIndependentEventTypes(this.settings, this.receiverRegistrationStore))
                .secretStore(this.secretStore)
                .observations(this.observations)
                .pushEndpointRefusal(
                        pushEndpointRefusal(this.settings, this.receiverRegistrationStore, this.pushEndpointPolicy))
                .setFactory(this.setFactory)
                .maxSetSize(this.settings.maxSetSize())
                .profiles(this.settings.profiles())
                .streamStore(this.streamStore)
                .subjectStore(this.subjectStore)
                .outboxStore(this.outboxStore)
                .metrics(this.metrics)
                .subjectMapper(this.subjectMapper)
                .eventMapper(this.eventMapper)
                .clock(this.clock)
                .eventFilter(this.eventFilter)
                .receiverRegistrationStore(this.receiverRegistrationStore);
            if (this.delivery != null) {
                dispatcher.delivery(this.delivery);
            }
            if (this.pushSettings != null) {
                dispatcher.pushSettings(this.pushSettings);
            }
            if (this.pollSettings != null) {
                dispatcher.pollSettings(this.pollSettings);
            }
            if (this.outboxListener != null) {
                dispatcher.outboxListener(this.outboxListener);
            }
            if (this.lock != null) {
                dispatcher.lock(this.lock);
            }
            if (this.afterCommit != null) {
                dispatcher.afterCommit(this.afterCommit);
            }
            if (this.pusher != null) {
                dispatcher.pusher(this.pusher);
            }
            dispatcher.threads(this.threads);
            if (this.pushExecutor != null) {
                dispatcher.pushExecutor(this.pushExecutor);
            }
            return new SsfTransmitter(this, dispatcher.build(), true);
        }

    }

}
