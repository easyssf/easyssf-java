package org.easyssf.transmitter;

import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import org.easyssf.core.SsfProfile;
import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.core.scim.SsfScimEvent;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.delivery.InMemorySsfEventQueue;
import org.easyssf.transmitter.delivery.SsfEventDispatcher;
import org.easyssf.transmitter.delivery.SsfEventQueue;
import org.easyssf.transmitter.delivery.poll.DefaultSsfPollService;
import org.easyssf.transmitter.delivery.poll.SsfPollService;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.metadata.DefaultSseTransmitterMetadataProvider;
import org.easyssf.transmitter.metadata.DefaultSsfTransmitterMetadataProvider;
import org.easyssf.transmitter.metadata.SseTransmitterMetadataProvider;
import org.easyssf.transmitter.metadata.SsfTransmitterMetadataProvider;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.SsfSetFactory;
import org.easyssf.transmitter.set.SsfSetSigner;
import org.easyssf.transmitter.stream.DefaultSsfStreamService;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.InMemorySsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamEventFilter;
import org.easyssf.transmitter.stream.SsfStreamManagementService;
import org.easyssf.transmitter.stream.SsfStreamReaderService;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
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
 * builder} is given other stores and another queue.
 *
 * <p>
 * A transmitter is one issuer. An application with tenants has one per tenant, see
 * {@link SsfTransmitters}; they may share their store, queue and pusher, as everything a
 * transmitter keeps there is kept for its issuer.
 */
public class SsfTransmitter implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(SsfTransmitter.class);

    private final SsfTransmitterSettings settings;

    private final SsfSetSigner signer;

    private final SsfTransmitterMetadataProvider metadataProvider;

    private final SsfEventQueue eventQueue;

    private final SsfEventDispatcher dispatcher;

    /** whether the dispatcher was made by the builder and is closed with this */
    private final boolean ownsDispatcher;

    private final DefaultSsfStreamService streamService;

    private final SsfReceiverRegistrationStore receiverRegistrations;

    private final SsfPollService pollService;

    private final SseTransmitterMetadataProvider sseMetadataProvider;

    private SsfTransmitter(Builder builder, SsfEventDispatcher dispatcher, boolean ownsDispatcher) {
        this.settings = builder.settings;
        this.signer = builder.signer;
        this.metadataProvider = builder.metadataProvider;
        this.eventQueue = builder.eventQueue;
        this.dispatcher = dispatcher;
        this.ownsDispatcher = ownsDispatcher;
        this.receiverRegistrations = builder.receiverRegistrationStore;
        this.sseMetadataProvider = (builder.sseMetadataProvider != null) ? builder.sseMetadataProvider
                : new DefaultSseTransmitterMetadataProvider(this.metadataProvider);
        this.streamService = new DefaultSsfStreamService(this.settings, builder.streamStore, builder.subjectStore,
                this.receiverRegistrations, this.dispatcher,
                (streamId) -> this.metadataProvider.getPollEndpoint(this.settings, streamId), builder.clock,
                builder.verificationListener);
        this.pollService = (builder.pollService != null) ? builder.pollService
                : new DefaultSsfPollService(this.settings, this.streamService, this.eventQueue);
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
        SsfAssert.notNull(event, "event must not be null");
        SsfAssert.notNull(event.subject(), "the event must have a subject");
        return publish(event.eventType(), SsfSubject.from(event.subject().claims()), event.payload());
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
     * Stops pushing. What waits for delivery stays in the queue.
     */
    @Override
    public void close() {
        if (this.ownsDispatcher) {
            this.dispatcher.close();
        }
    }

    /**
     * Builds an {@link SsfTransmitter} from its settings, its signer and what it works
     * with. Several transmitters, one per tenant, may be given the same stores, queue,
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

        private SsfEventQueue eventQueue = new InMemorySsfEventQueue();

        private SsfSetPusher pusher;

        private SsfSetFactory setFactory = new SsfSetFactory();

        private Executor pushExecutor;

        private InstantSource clock = InstantSource.system();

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
         * answered at once from the queue of the builder; another one has to be given
         * that queue and what finds the streams itself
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
         * @param eventQueue where the SETs wait for delivery, in memory by default
         */
        public Builder eventQueue(SsfEventQueue eventQueue) {
            SsfAssert.notNull(eventQueue, "eventQueue must not be null");
            this.eventQueue = eventQueue;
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
         * @param clock the clock the transmitter notes at a stream when it was created
         * and changed
         */
        public Builder clock(InstantSource clock) {
            SsfAssert.notNull(clock, "clock must not be null");
            this.clock = clock;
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
         * work on the stream store, subject store and queue this builder is given; the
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
            if (this.dispatcher != null) {
                return new SsfTransmitter(this, this.dispatcher, false);
            }
            SsfEventDispatcher.Builder dispatcher = SsfEventDispatcher.builder(this.settings.issuer(), this.signer)
                .registeredSubjectsOnly(this.settings.deliversRegisteredSubjectsOnly())
                .setFactory(this.setFactory)
                .streamStore(this.streamStore)
                .subjectStore(this.subjectStore)
                .eventQueue(this.eventQueue)
                .eventFilter(this.eventFilter)
                .receiverRegistrationStore(this.receiverRegistrationStore);
            if (this.pusher != null) {
                dispatcher.pusher(this.pusher);
            }
            if (this.pushExecutor != null) {
                dispatcher.pushExecutor(this.pushExecutor);
            }
            return new SsfTransmitter(this, dispatcher.build(), true);
        }

    }

}
