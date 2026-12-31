package org.easyssf.transmitter.stream;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfProfile;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamEvent;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamState;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.metrics.SsfTransmitterMetrics;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfTransmitterException.Reason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link SsfStreamManagementService} and the {@link SsfStreamReaderService} of a
 * transmitter: keeps the streams in a {@link SsfStreamStore} and the subjects of each in
 * a {@link SsfStreamSubjectStore}, limits what a receiver may have by its
 * {@link org.easyssf.transmitter.receiver.SsfReceiverRegistration}, and tells the
 * {@link SsfStreamDispatch dispatcher} when a stream changes.
 */
public class DefaultSsfStreamService
        implements SsfStreamManagementService, SsfStreamReaderService, SsfStreamAdministrationService {

    /**
     * The attribute of a stream that notes when its receiver asked for a verification
     * last, in seconds since the epoch.
     */
    public static final String VERIFICATION_REQUESTED_AT = "easyssf.verification-requested-at";

    private static final Logger logger = LoggerFactory.getLogger(DefaultSsfStreamService.class);

    private final SsfTransmitterSettings settings;

    /**
     * Held while a stream is created or changed: both read the store and then write to
     * it, and two receivers, or one receiver twice, must not do that at the same time. A
     * lock rather than synchronized, which pins virtual threads before JDK 24.
     */
    private final ReentrantLock streamChangeLock = new ReentrantLock();

    /**
     * how long a change waits for another one that is under way, here or on another node
     */
    private static final Duration LOCK_WAIT = Duration.ofSeconds(10);

    /** after how long a node that died while it changed streams lets the others go on */
    private static final Duration LOCK_LEASE = Duration.ofSeconds(30);

    private final SsfTransmitterLock lock;

    private final SsfTransmitterMetrics metrics;

    private final SsfSubjectMapper subjectMapper;

    private final SsfStreamStore streamStore;

    private final SsfStreamSubjectStore subjectStore;

    private final SsfStreamDispatch dispatcher;

    private final Function<String, URI> pollEndpoint;

    private final InstantSource clock;

    private final Consumer<SsfEventStream> verificationListener;

    private final SsfPushEndpointPolicy pushEndpointPolicy;

    private final SsfSecretStore secretStore;

    private final Consumer<Duration> inactivityTimeoutSeen;

    private final SsfReceiverRegistrationStore receiverRegistrations;

    /**
     * For a subclass:
     * {@code new MyStreamService(DefaultSsfStreamService.builder(settings, dispatcher)...)}.
     */
    protected DefaultSsfStreamService(Builder builder) {
        this.settings = builder.settings;
        this.dispatcher = builder.dispatcher;
        this.streamStore = builder.streamStore;
        this.subjectStore = builder.subjectStore;
        this.receiverRegistrations = builder.receiverRegistrationStore;
        this.pollEndpoint = builder.pollEndpoint;
        this.clock = builder.clock;
        this.verificationListener = builder.verificationListener;
        this.pushEndpointPolicy = builder.pushEndpointPolicy;
        this.secretStore = builder.secretStore;
        this.inactivityTimeoutSeen = builder.inactivityTimeoutSeen;
        this.lock = builder.lock;
        this.metrics = builder.metrics;
        this.subjectMapper = builder.subjectMapper;
    }

    /**
     * @param settings the settings of the transmitter
     * @param dispatcher gets events to the streams, and is told when one changes
     */
    public static Builder builder(SsfTransmitterSettings settings, SsfStreamDispatch dispatcher) {
        SsfAssert.notNull(settings, "settings must not be null");
        SsfAssert.notNull(dispatcher, "dispatcher must not be null");
        return new Builder(settings, dispatcher);
    }

    @Override
    public SsfStreamConfiguration createStream(String receiver, SsfStreamRequest request) {
        SsfAssert.hasText(receiver, "receiver must not be empty");
        SsfAssert.notNull(request, "request must not be null");
        checkDelivery(receiver, request);
        String changing = lockStreams();
        SsfEventStream stream;
        String header = authorizationHeader(request);
        String reference = null;
        SsfSecretStore.Context secretOf = null;
        try {
            String streamId = UUID.randomUUID().toString();
            if (header != null) {
                // the stream is kept with what stands for the header
                secretOf = new SsfSecretStore.Context(this.settings.issuer(), receiver, streamId);
                reference = this.secretStore.store(secretOf, header);
                request = withAuthorizationHeader(request, reference);
            }
            SsfStreamConfiguration configuration = configuration(streamId, receiver, request);
            checkOtherStreams(receiver, configuration, true);
            // enabled, unless the registration of the receiver says how its streams start
            SsfStreamState status = registration(receiver).flatMap(SsfReceiverRegistration::defaultStreamStatus)
                .orElse(SsfStreamState.ENABLED);
            stream = SsfEventStream.builder(receiver)
                .configuration(configuration)
                .request(request)
                .status(status.value(), null)
                .metadata(SsfStreamMetadata.createdAt(this.clock.instant()))
                .build();
            this.streamStore.save(stream);
            logger.info("Created stream " + streamId + " of receiver " + receiver + " ("
                    + stream.configuration().deliveryMethod() + ", " + status.value() + ")");
        }
        catch (RuntimeException ex) {
            // no stream, no secret
            forget(secretOf, reference);
            throw ex;
        }
        finally {
            unlockStreams(changing);
        }
        if (verifiesAfterCreation(receiver)) {
            verifyAfterCreation(stream);
        }
        return stream.configuration();
    }

    private boolean verifiesAfterCreation(String receiver) {
        return registration(receiver).flatMap(SsfReceiverRegistration::verifyStreamAfterCreation)
            .orElseGet(this.settings::verifyStreamAfterCreation);
    }

    /**
     * Sends a verification event to a stream that was just created, without a
     * {@code state} as nobody asked for it (SSF 1.0, section 8.1.4.1). It is pushed a
     * moment later, when the receiver has the answer that tells it the stream. The stream
     * is there whether this works or not: a failure is logged and the receiver can ask
     * for a verification itself.
     */
    private void verifyAfterCreation(SsfEventStream stream) {
        try {
            SsfStreamEvent verification = SsfStreamEvent.verification(null);
            String jti = this.dispatcher.dispatch(stream, verification.eventType(),
                    SsfSubjectIdentifiers.opaque(stream.streamId()), verification.payload(),
                    this.settings.verifyStreamAfterCreationDelay());
            logger.debug("SsfStreamVerification: queued for the new stream " + stream.streamId() + " jti=" + jti);
        }
        catch (RuntimeException ex) {
            logger.warn("SsfStreamVerification: not sent to the new stream " + stream.streamId() + ": "
                    + SsfUris.reasonOf(ex));
        }
    }

    @Override
    public List<SsfStreamConfiguration> getStreams(String receiver) {
        // reading all streams of a receiver names each of them
        return this.streamStore.findByReceiver(this.settings.issuer(), receiver)
            .stream()
            .map(this::seen)
            .map(SsfEventStream::configuration)
            .toList();
    }

    @Override
    public SsfStreamConfiguration getStream(String receiver, String streamId) {
        return getEventStream(receiver, streamId).configuration();
    }

    private SsfSecretStore.Context secretOf(SsfEventStream stream) {
        return new SsfSecretStore.Context(this.settings.issuer(), stream.receiver(), stream.streamId());
    }

    private static String authorizationHeader(SsfStreamRequest request) {
        return request.delivery().map(SsfStreamDelivery::authorizationHeader).orElse(null);
    }

    private static SsfStreamRequest withAuthorizationHeader(SsfStreamRequest request, String header) {
        return request.merge(SsfStreamRequest.builder()
            .delivery(request.delivery().orElseThrow().withAuthorizationHeader(header))
            .build());
    }

    /**
     * Has a secret removed that no stream needs any more. That it could not be removed
     * changes nothing for the stream.
     */
    private void forget(SsfSecretStore.Context context, String reference) {
        if (reference == null) {
            return;
        }
        try {
            this.secretStore.delete(context, reference);
        }
        catch (RuntimeException ex) {
            logger.warn("Could not remove the secret of stream " + context.streamId() + " of receiver "
                    + context.receiver() + ": " + ex.getClass().getName());
        }
    }

    @Override
    public SsfStreamConfiguration updateStream(String receiver, String streamId, SsfStreamRequest changes) {
        return change(receiver, streamId, changes, true);
    }

    @Override
    public SsfStreamConfiguration replaceStream(String receiver, String streamId, SsfStreamRequest replacement) {
        return change(receiver, streamId, replacement, false);
    }

    private SsfStreamConfiguration change(String receiver, String streamId, SsfStreamRequest request, boolean merge) {
        SsfAssert.notNull(request, "request must not be null");
        String changing = lockStreams();
        SsfEventStream changed;
        boolean saved = false;
        String reference = null;
        String replaced = null;
        SsfSecretStore.Context secretOf = null;
        try {
            SsfEventStream stream = getEventStream(receiver, streamId);
            SsfStreamRequest supplied = merge ? stream.request().merge(request) : request;
            checkDelivery(receiver, supplied);
            secretOf = secretOf(stream);
            // a delivery the request names brings its header, or none; one that is
            // kept is kept with what stands for its header
            boolean deliveryNamed = !merge || request.delivery().isPresent();
            if (deliveryNamed) {
                replaced = stream.pushAuthorizationHeader();
                String header = authorizationHeader(supplied);
                if (header != null) {
                    reference = this.secretStore.store(secretOf, header);
                    supplied = withAuthorizationHeader(supplied, reference);
                }
            }
            SsfStreamConfiguration configuration = configuration(stream.streamId(), receiver, supplied);
            checkOtherStreams(receiver, configuration, false);
            // the event types it asks for now and did not ask for before are the ones it
            // may take from the other stream of its receiver
            Set<String> asked = new HashSet<>(supplied.eventsRequested().orElse(List.of()));
            stream.request().eventsRequested().orElse(List.of()).forEach(asked::remove);
            configuration = shareEventTypes(receiver, configuration, supplied, asked);
            changed = stream.toBuilder()
                .configuration(configuration)
                .request(supplied)
                .metadata(stream.metadata().withUpdatedAt(this.clock.instant()))
                .build();
            this.streamStore.save(changed);
            saved = true;
            // while the streams are locked, see setStatus
            this.dispatcher.streamChanged(changed);
        }
        catch (RuntimeException ex) {
            // the stream stays as it was, with the secret it had
            if (!saved && reference != null && !reference.equals(replaced)) {
                forget(secretOf, reference);
            }
            throw ex;
        }
        finally {
            unlockStreams(changing);
        }
        if (replaced != null && !replaced.equals(reference)) {
            forget(secretOf, replaced);
        }
        logger.info((merge ? "Updated" : "Replaced") + " stream " + changed.streamId());
        return changed.configuration();
    }

    @Override
    public void deleteStream(String receiver, String streamId) {
        String changing = lockStreams();
        try {
            deleteLocked(receiver, streamId);
        }
        finally {
            unlockStreams(changing);
        }
    }

    /**
     * Takes the lock under which the streams of this transmitter are changed: the one the
     * instances of the application share, then the one of this process. A change that
     * waits too long for another is refused, to be tried again.
     * @return who holds the shared lock, to give it back with
     */
    private String lockStreams() {
        String name = SsfTransmitterLock.streamsOf(this.settings.issuer());
        String holder = UUID.randomUUID().toString();
        long deadline = System.nanoTime() + LOCK_WAIT.toNanos();
        while (!this.lock.tryAcquire(name, holder, LOCK_LEASE)) {
            if (System.nanoTime() >= deadline) {
                throw new SsfTransmitterException(Reason.CONFLICT,
                        "The streams of the transmitter are being changed, try again");
            }
            try {
                Thread.sleep(20);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new SsfTransmitterException(Reason.CONFLICT,
                        "The streams of the transmitter are being changed, try again");
            }
        }
        this.streamChangeLock.lock();
        return holder;
    }

    private void unlockStreams(String holder) {
        this.streamChangeLock.unlock();
        this.lock.release(SsfTransmitterLock.streamsOf(this.settings.issuer()), holder);
    }

    private void deleteLocked(String receiver, String streamId) {
        SsfEventStream stream = getEventStream(receiver, streamId);
        this.streamStore.delete(this.settings.issuer(), stream.streamId());
        this.dispatcher.streamDeleted(stream);
        // the other stream of the receiver gets the event types it asked for and left
        // to this one
        for (SsfEventStream other : this.streamStore.findByReceiver(this.settings.issuer(), receiver)) {
            SsfStreamConfiguration alone = configuration(other.streamId(), receiver, other.request(), null);
            if (!alone.eventsDelivered().equals(other.configuration().eventsDelivered())) {
                this.streamStore.save(other.toBuilder()
                    .configuration(alone)
                    .metadata(other.metadata().withUpdatedAt(this.clock.instant()))
                    .build());
            }
        }
        this.subjectStore.clear(this.settings.issuer(), stream.streamId());
        forget(secretOf(stream), stream.pushAuthorizationHeader());
        logger.info("Deleted stream " + stream.streamId() + " of receiver " + receiver);
    }

    @Override
    public int deleteStreams() {
        List<SsfEventStream> streams = this.streamStore.findAll(this.settings.issuer());
        streams.forEach((stream) -> deleteStream(stream.receiver(), stream.streamId()));
        return streams.size();
    }

    @Override
    public SsfStreamStatus getStatus(String receiver, String streamId) {
        return getEventStream(receiver, streamId).status();
    }

    @Override
    public SsfStreamStatus updateStatus(String receiver, String streamId, String status, String reason) {
        // asked for by the receiver, which knows of it: no stream updated event
        return setStatus(() -> getEventStream(receiver, streamId), status, reason, false).status();
    }

    /**
     * Sets the status of a stream. Either side may: the receiver through the stream
     * management API (SSF 1.0, section 8.1.2.2), also for a status the transmitter set,
     * which the specification does not forbid, and the transmitter by itself.
     * @param byTransmitter whether the transmitter changes the status by itself, which
     * the receiver is told with a stream updated event (SSF 1.0, section 8.1.5)
     */
    private SsfEventStream setStatus(Supplier<SsfEventStream> find, String status, String reason,
            boolean byTransmitter) {
        if (SsfStreamState.from(status) == null) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST,
                    "status must be one of " + SsfStreamState.names());
        }
        String changing = lockStreams();
        SsfEventStream changed;
        try {
            SsfEventStream stream = find.get();
            if (byTransmitter && status.equals(stream.status().status())) {
                return stream;
            }
            SsfStreamMetadata metadata = stream.metadata().withUpdatedAt(this.clock.instant());
            if (SsfStreamStatus.DISABLED.equals(status) && !stream.isDisabled()) {
                // what is queued from here on for the stream as it was is told from what
                // is queued for the stream once it is enabled again, see
                // SsfStreamMetadata#generation
                metadata = metadata.withGeneration(metadata.generation() + 1);
            }
            changed = stream.toBuilder().status(status, reason).metadata(metadata).build();
            if (stream.isDisabled() && !changed.isDisabled()) {
                // a disabled stream keeps nothing for later (SSF 1.0, section 8.1.2):
                // what
                // a publisher queued since, which had read the stream before it was
                // disabled and has not looked again yet, is dropped as the stream leaves
                // that status, and not delivered by it. Before the stream is stored as it
                // is now: whoever reads it from then on publishes to a stream that is not
                // disabled, and what it queues is not to be dropped
                this.dispatcher.streamChanged(stream);
            }
            this.streamStore.save(changed);
            // first what waits is held or dropped, then the event about it is sent: it is
            // the one event a paused or disabled stream still gets. And while the streams
            // are locked: a change that is told to the delivery after a later one was
            // made would undo it, and drop for a stream that is enabled again what
            // was published since
            this.dispatcher.streamChanged(changed);
        }
        finally {
            unlockStreams(changing);
        }
        logger.info("Stream " + changed.streamId() + " is " + status);
        if (byTransmitter) {
            SsfStreamEvent updated = SsfStreamEvent.updated(status, reason);
            this.dispatcher.dispatch(changed, updated.eventType(), SsfSubjectIdentifiers.opaque(changed.streamId()),
                    updated.payload());
            logger.debug("SsfStreamUpdated: sent to stream " + changed.streamId());
        }
        return changed;
    }

    /**
     * A receiver may ask for a verification once in
     * {@link SsfTransmitterSettings#minVerificationInterval()}; a request that comes
     * sooner is refused with 429 (SSF 1.0, sections 8.1.1 and 8.1.4.2). When it asked
     * last is noted at the stream, where every instance of the application finds it. What
     * the transmitter sends by itself does not count.
     */
    private SsfEventStream allowVerification(String receiver, String streamId) {
        Duration interval = minVerificationInterval(receiver);
        if (interval.isZero()) {
            return getEventStream(receiver, streamId);
        }
        String changing = lockStreams();
        try {
            SsfEventStream stream = getEventStream(receiver, streamId);
            Instant now = this.clock.instant();
            String requestedAt = stream.metadata().attribute(VERIFICATION_REQUESTED_AT);
            if (requestedAt != null) {
                Instant next = Instant.ofEpochSecond(Long.parseLong(requestedAt)).plus(interval);
                if (now.isBefore(next)) {
                    this.metrics.verificationRefused(this.settings.issuer(), receiver);
                    throw new SsfTransmitterException(Reason.TOO_MANY_REQUESTS,
                            "A verification can be requested once in " + interval.toSeconds() + " seconds",
                            Duration.between(now, next));
                }
            }
            // not a change of the stream: the time it was updated stays
            SsfEventStream noted = stream.toBuilder()
                .metadata(stream.metadata()
                    .withAttribute(VERIFICATION_REQUESTED_AT, String.valueOf(now.getEpochSecond())))
                .build();
            this.streamStore.save(noted);
            return noted;
        }
        finally {
            unlockStreams(changing);
        }
    }

    /**
     * The subject the application publishes events about, for one a receiver names: the
     * streams are asked with that one when an event comes. A subject the receiver has no
     * business with is not found (SSF 1.0, section 8.1.3.2).
     */
    private Map<String, Object> own(SsfEventStream stream, Map<String, Object> named) {
        SsfEventMappingContext context = SsfEventMappingContext.of(stream, null, null,
                () -> registration(stream.receiver()), this.subjectMapper);
        Map<String, Object> subject = this.subjectMapper.fromReceiver(context, named);
        if (subject == null || subject.isEmpty()) {
            throw new SsfTransmitterException(Reason.NOT_FOUND, "There is no such subject");
        }
        return subject;
    }

    /**
     * After how long without activity a stream of the receiver expires: what its
     * registration says, {@link Duration#ZERO} there for never, or what the transmitter
     * says for all receivers.
     * @return the timeout, {@code null} for none
     */
    private Duration inactivityTimeout(String receiver) {
        Optional<Duration> own = registration(receiver).flatMap(SsfReceiverRegistration::inactivityTimeout);
        if (own.isPresent()) {
            if (!own.get().isZero()) {
                this.inactivityTimeoutSeen.accept(own.get());
            }
            return own.get().isZero() ? null : own.get();
        }
        return this.settings.inactivityTimeout();
    }

    /**
     * The interval of the receiver if its registration has one, else the one of the
     * transmitter.
     */
    private Duration minVerificationInterval(String receiver) {
        return registration(receiver).flatMap(SsfReceiverRegistration::minVerificationInterval)
            .orElseGet(this.settings::minVerificationInterval);
    }

    // ---- what the application does with the streams

    @Override
    public List<SsfEventStream> getEventStreams() {
        return this.streamStore.findAll(this.settings.issuer());
    }

    @Override
    public Optional<SsfEventStream> findEventStream(String streamId) {
        return (streamId != null) ? this.streamStore.find(this.settings.issuer(), streamId) : Optional.empty();
    }

    private SsfEventStream existing(String streamId) {
        return findEventStream(streamId)
            .orElseThrow(() -> new SsfTransmitterException(Reason.NOT_FOUND, "The transmitter has no such stream"));
    }

    @Override
    public SsfStreamStatus updateStatus(String streamId, String status, String reason) {
        return setStatus(() -> existing(streamId), status, reason, true).status();
    }

    @Override
    public void deleteStream(String streamId) {
        SsfEventStream stream = existing(streamId);
        deleteStream(stream.receiver(), stream.streamId());
    }

    @Override
    public List<SsfEventStream> expireInactiveStreams() {
        // the timeout of each receiver, looked up once: its own, or the transmitter's
        Map<String, Optional<Duration>> timeouts = new HashMap<>();
        Instant now = this.clock.instant();
        List<SsfEventStream> expired = new ArrayList<>();
        for (SsfEventStream stream : this.streamStore.findAll(this.settings.issuer())) {
            Duration timeout = timeouts
                .computeIfAbsent(stream.receiver(), (receiver) -> Optional.ofNullable(inactivityTimeout(receiver)))
                .orElse(null);
            if (timeout == null || Duration.between(stream.metadata().lastActivityAt(), now).compareTo(timeout) < 0) {
                continue;
            }
            String reason = "No activity of the receiver for " + timeout.toSeconds() + " seconds";
            try {
                switch (this.settings.inactivityAction()) {
                    case PAUSE -> {
                        // a stream its receiver paused or that is disabled stays as it is
                        if (!stream.isEnabled()) {
                            continue;
                        }
                        updateStatus(stream.streamId(), SsfStreamStatus.PAUSED, reason);
                    }
                    case DISABLE -> {
                        if (stream.isDisabled()) {
                            continue;
                        }
                        updateStatus(stream.streamId(), SsfStreamStatus.DISABLED, reason);
                    }
                    default -> deleteStream(stream.streamId());
                }
                logger.info("Stream " + stream.streamId() + " of receiver " + stream.receiver() + ": "
                        + this.settings.inactivityAction() + " after " + timeout + " without activity");
                expired.add(stream);
            }
            catch (SsfTransmitterException ex) {
                // another instance was faster: the stream is gone or has the status
                logger.debug("Stream " + stream.streamId() + " was not expired: " + ex.getMessage());
            }
        }
        return expired;
    }

    @Override
    public void sendVerification(String streamId) {
        SsfEventStream stream = existing(streamId);
        SsfStreamEvent verification = SsfStreamEvent.verification(null);
        String jti = this.dispatcher.dispatch(stream, verification.eventType(),
                SsfSubjectIdentifiers.opaque(stream.streamId()), verification.payload());
        if (jti == null) {
            logger.info("SsfStreamVerification: not sent to stream " + stream.streamId() + ", which is disabled");
            return;
        }
        logger.debug("SsfStreamVerification: sent to stream " + stream.streamId() + " jti=" + jti);
    }

    @Override
    public void addSubject(String receiver, String streamId, Map<String, Object> named) {
        checkSubject(named);
        SsfEventStream of = getEventStream(receiver, streamId);
        Map<String, Object> subject = own(of, named);
        String stream = of.streamId();
        if (this.settings.deliversRegisteredSubjectsOnly()) {
            this.subjectStore.register(this.settings.issuer(), stream, subject, SsfStreamSubjectStore.Kind.FOLLOWED);
        }
        else {
            this.subjectStore.unregister(this.settings.issuer(), stream, subject);
        }
    }

    @Override
    public void removeSubject(String receiver, String streamId, Map<String, Object> named) {
        checkSubject(named);
        SsfEventStream of = getEventStream(receiver, streamId);
        Map<String, Object> subject = own(of, named);
        String stream = of.streamId();
        if (this.settings.deliversRegisteredSubjectsOnly()) {
            this.subjectStore.unregister(this.settings.issuer(), stream, subject);
        }
        else {
            this.subjectStore.register(this.settings.issuer(), stream, subject, SsfStreamSubjectStore.Kind.EXCLUDED);
        }
    }

    private static void checkSubject(Map<String, Object> subject) {
        SsfSubject parsed = SsfSubject.from(subject);
        if (parsed.identifier() == null && parsed.members().isEmpty()) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "subject must be a subject identifier");
        }
    }

    @Override
    public void requestVerification(String receiver, String streamId, String state) {
        // a disabled stream gets a verification event only if the transmitter sends
        // them whatever the status. If it does not, the request is not counted for the
        // interval either: nothing was sent that the receiver could ask for too often
        if (!sendsVerification(getEventStream(receiver, streamId))) {
            logger
                .debug("SsfStreamVerification: requested for stream " + streamId + ", which is disabled and gets none");
            return;
        }
        SsfEventStream stream = allowVerification(receiver, streamId);
        // SSF 1.0, section 4.1.9 asks for a txn; a verification is a transaction of its
        // own
        SsfStreamEvent verification = SsfStreamEvent.verification(state);
        String jti = this.dispatcher.dispatch(stream, verification.eventType(),
                SsfSubjectIdentifiers.opaque(stream.streamId()), verification.payload());
        if (jti == null) {
            // disabled meanwhile, or the dispatcher holds verification events back
            logger.debug("SsfStreamVerification: requested for stream " + stream.streamId() + ", not sent");
            return;
        }
        logger.debug("SsfStreamVerification: requested for stream " + stream.streamId() + " jti=" + jti);
        this.verificationListener.accept(stream);
    }

    /**
     * Whether a verification event is sent to the stream as it is: to a disabled one only
     * if the registration of its receiver says so
     * ({@link SsfReceiverRegistration#verificationRegardlessOfStatus()}).
     */
    private boolean sendsVerification(SsfEventStream stream) {
        return !stream.isDisabled()
                || registration(stream.receiver()).flatMap(SsfReceiverRegistration::verificationRegardlessOfStatus)
                    .orElse(false);
    }

    @Override
    public SsfEventStream getEventStream(String receiver, String streamId) {
        if (streamId == null || streamId.isBlank()) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "stream_id is required");
        }
        return seen(this.streamStore.find(this.settings.issuer(), streamId)
            .filter((stream) -> stream.receiver().equals(receiver))
            .orElseThrow(() -> new SsfTransmitterException(Reason.NOT_FOUND, "There is no such stream")));
    }

    @Override
    public SsfEventStream refresh(SsfEventStream stream) {
        SsfAssert.notNull(stream, "stream must not be null");
        return this.streamStore.find(this.settings.issuer(), stream.streamId())
            .filter((current) -> current.receiver().equals(stream.receiver()))
            .orElseThrow(() -> new SsfTransmitterException(Reason.NOT_FOUND, "There is no such stream"));
    }

    /**
     * Notes that the receiver of a stream was seen: it polled, or it called the stream
     * management API for the stream, both of which come by here. That is what an
     * inactivity timeout counts from (SSF 1.0, section 8.1.1). It is written a tenth of
     * the timeout after it was written last at the earliest, so that a receiver that
     * polls every second does not make the store write every second; and not at all for a
     * receiver without a timeout.
     */
    private SsfEventStream seen(SsfEventStream stream) {
        Duration timeout = inactivityTimeout(stream.receiver());
        if (timeout == null) {
            return stream;
        }
        Instant now = this.clock.instant();
        Duration step = timeout.dividedBy(10);
        if (Duration.between(stream.metadata().lastActivityAt(), now).compareTo(step) >= 0) {
            this.streamStore.touch(this.settings.issuer(), stream.streamId(), now);
        }
        return stream;
    }

    /**
     * A receiver has one stream, a second one is refused (SSF 1.0, section 8.1.1.1). With
     * {@link SsfTransmitterSettings#streamPerDeliveryMethod()} it may have one that is
     * pushed to and one it polls, which deliver different event types: each stream gets a
     * SET of its own for an event, so an event type that two streams deliver would reach
     * the receiver twice, under two {@code jti}s.
     *
     * <p>
     * A stream that is created must not ask for an event type the other stream delivers:
     * a new stream does not take anything from one that exists. A stream that is changed
     * may, see {@link #shareEventTypes}.
     * @param configuration the stream as it is going to be
     * @param created whether the stream is new
     */
    private void checkOtherStreams(String receiver, SsfStreamConfiguration configuration, boolean created) {
        for (SsfEventStream other : this.streamStore.findByReceiver(this.settings.issuer(), receiver)) {
            if (other.streamId().equals(configuration.streamId())) {
                continue;
            }
            if (!this.settings.streamPerDeliveryMethod()) {
                throw new SsfTransmitterException(Reason.CONFLICT, "The receiver has a stream already");
            }
            boolean push = SsfDeliveryMethod.fromUri(configuration.deliveryMethod()) == SsfDeliveryMethod.PUSH;
            if (other.isPush() == push) {
                throw new SsfTransmitterException(Reason.CONFLICT,
                        "The receiver has a stream that is " + (push ? "pushed to" : "polled") + " already");
            }
            List<String> both = configuration.eventsDelivered()
                .stream()
                .filter(other.configuration().eventsDelivered()::contains)
                .toList();
            if (created && !both.isEmpty()) {
                throw new SsfTransmitterException(Reason.CONFLICT,
                        "The other stream of the receiver delivers these event types already: " + both);
            }
        }
    }

    /**
     * Sees that the two streams of a receiver deliver different event types after one of
     * them was changed, without an event type falling between them. What a stream
     * delivers is for the transmitter to say, as a part of what the receiver asked for
     * (SSF 1.0, section 8.1.1, {@code events_delivered}); what it asked for stays as it
     * wrote it.
     * <ul>
     * <li>An event type the changed stream asks for <em>now</em> and the other stream
     * delivers moves to the changed stream: that is how a receiver has an event pushed
     * that it fetched so far, in one request and without missing an event.</li>
     * <li>An event type the changed stream asked for all along and the other stream
     * delivers stays with the other stream, so that changing something else about a
     * stream does not take events back.</li>
     * <li>An event type the other stream asks for and nobody delivers any more goes to
     * the other stream.</li>
     * </ul>
     * SETs that wait for a stream are delivered by that stream whatever becomes of the
     * event type.
     * @param configuration the changed stream as its request alone would make it
     * @param asked the event types it asks for now and did not before
     * @return the changed stream as it is going to be
     */
    private SsfStreamConfiguration shareEventTypes(String receiver, SsfStreamConfiguration configuration,
            SsfStreamRequest request, Set<String> asked) {
        SsfStreamConfiguration changed = configuration;
        for (SsfEventStream other : this.streamStore.findByReceiver(this.settings.issuer(), receiver)) {
            if (other.streamId().equals(configuration.streamId())) {
                continue;
            }
            // what the other stream keeps: all it delivers but what was just asked for
            List<String> kept = other.configuration()
                .eventsDelivered()
                .stream()
                .filter((eventType) -> !asked.contains(eventType))
                .toList();
            List<String> delivered = configuration.eventsDelivered()
                .stream()
                .filter((eventType) -> !kept.contains(eventType))
                .toList();
            changed = configuration(configuration.streamId(), receiver, request, delivered);
            // and what it gets: what it asks for and the changed stream does not deliver
            List<String> othersNow = configuration(other.streamId(), receiver, other.request(), null).eventsDelivered()
                .stream()
                .filter((eventType) -> !delivered.contains(eventType))
                .toList();
            if (!othersNow.equals(other.configuration().eventsDelivered())) {
                this.streamStore.save(other.toBuilder()
                    .configuration(configuration(other.streamId(), receiver, other.request(), othersNow))
                    .metadata(other.metadata().withUpdatedAt(this.clock.instant()))
                    .build());
                logger.info("Stream " + other.streamId() + " of receiver " + receiver + " delivers " + othersNow.size()
                        + " event type(s) now, after its other stream was changed");
            }
        }
        return changed;
    }

    /**
     * What is this transmitter's to decide about a request: whether it offers the
     * delivery method, and where it is willing to push. It calls that URL, which the
     * receiver chose: nothing but https is accepted (RFC 8935, section 5.1), unless the
     * settings name http URLs it pushes to, for development.
     */
    private void checkDelivery(String receiver, SsfStreamRequest request) {
        SsfStreamDelivery delivery = request.delivery().orElseGet(SsfStreamDelivery::poll);
        // what the transmitter offers, and of that what this receiver may ask for
        Set<SsfDeliveryMethod> deliveryMethods = registration(receiver)
            .map((registration) -> registration.deliveryMethodsOutOf(this.settings.deliveryMethods()))
            .orElseGet(this.settings::deliveryMethods);
        if (!deliveryMethods.contains(delivery.deliveryMethod())) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST,
                    "delivery.method must be one of " + deliveryMethods.stream().map(SsfDeliveryMethod::uri).toList());
        }
        // the names of the drafts, for receivers of the drafts
        if (delivery.hasLegacyMethod() && !speaksLegacyProfile(receiver)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST,
                    "delivery.method must be one of " + deliveryMethods.stream().map(SsfDeliveryMethod::uri).toList());
        }
        URI endpointUrl = delivery.endpointUrl();
        if (!delivery.isPush()) {
            return;
        }
        if (endpointUrl == null || endpointUrl.getHost() == null || endpointUrl.getFragment() != null) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "delivery.endpoint_url must be an https URL");
        }
        // where the transmitter is willing to push for this receiver
        this.pushEndpointPolicy
            .refusal(endpointUrl, new SsfPushEndpointPolicy.Context(this.settings, receiver, registration(receiver)))
            .ifPresent((refusal) -> {
                throw new SsfTransmitterException(Reason.INVALID_REQUEST, refusal);
            });
    }

    private SsfStreamConfiguration configuration(String streamId, String receiver, SsfStreamRequest request) {
        return configuration(streamId, receiver, request, null);
    }

    /**
     * @param delivered the event types the stream delivers, {@code null} for all it asks
     * for that the transmitter supports and the receiver may get
     */
    private SsfStreamConfiguration configuration(String streamId, String receiver, SsfStreamRequest request,
            List<String> delivered) {
        SsfStreamDelivery delivery = request.delivery().orElseGet(SsfStreamDelivery::poll);
        Optional<SsfReceiverRegistration> registration = registration(receiver);
        SsfStreamConfiguration.Builder configuration = SsfStreamConfiguration.builder(request);
        if (delivered != null) {
            configuration.eventsDelivered(delivered);
        }
        return configuration.streamId(streamId)
            .issuer(this.settings.issuer())
            .audience(registration.map(SsfReceiverRegistration::audience)
                .filter((audience) -> !audience.isEmpty())
                .orElseGet(() -> this.settings.audience(receiver)))
            // of what the transmitter supports, what this receiver may get
            .eventsSupported(registration.map((known) -> known.eventsOutOf(this.settings.eventsSupported()))
                .orElseGet(this.settings::eventsSupported))
            .inactivityTimeout(inactivityTimeout(receiver))
            .minVerificationInterval(
                    minVerificationInterval(receiver).isZero() ? null : minVerificationInterval(receiver))
            // the poll endpoint is this transmitter's, one per stream
            .delivery(delivery.isPush() ? delivery : delivery.withEndpointUrl(this.pollEndpoint.apply(streamId)))
            .build();
    }

    /**
     * What the transmitter knows of the receiver, empty for one that is not registered
     * and gets what every receiver gets.
     */
    private Optional<SsfReceiverRegistration> registration(String receiver) {
        return this.receiverRegistrations.findByName(this.settings.issuer(), receiver);
    }

    private boolean speaksLegacyProfile(String receiver) {
        return this.settings.profiles().contains(SsfProfile.SSE_CAEP)
                && registration(receiver).map((known) -> known.profile() == SsfProfile.SSE_CAEP).orElse(false);
    }

    /**
     * Builds a {@link DefaultSsfStreamService}. What it is not given keeps streams,
     * subjects and receivers in memory.
     */
    public static final class Builder {

        private final SsfTransmitterSettings settings;

        private final SsfStreamDispatch dispatcher;

        private SsfStreamStore streamStore = new InMemorySsfStreamStore();

        private SsfStreamSubjectStore subjectStore = new InMemorySsfStreamSubjectStore();

        private SsfReceiverRegistrationStore receiverRegistrationStore = new InMemorySsfReceiverRegistrationStore();

        private Function<String, URI> pollEndpoint;

        private InstantSource clock = InstantSource.system();

        private SsfPushEndpointPolicy pushEndpointPolicy = SsfPushEndpointPolicy.standard();

        private SsfSecretStore secretStore = SsfSecretStore.plain();

        private Consumer<SsfEventStream> verificationListener = (stream) -> {
        };

        private Consumer<Duration> inactivityTimeoutSeen = (timeout) -> {
        };

        private SsfTransmitterLock lock = SsfTransmitterLock.local();

        private SsfTransmitterMetrics metrics = SsfTransmitterMetrics.NOOP;

        private SsfSubjectMapper subjectMapper = SsfSubjectMapper.IDENTITY;

        private Builder(SsfTransmitterSettings settings, SsfStreamDispatch dispatcher) {
            this.settings = settings;
            this.dispatcher = dispatcher;
            // where a transmitter has it unless its metadata says otherwise
            this.pollEndpoint = (streamId) -> URI.create(settings.issuer() + "/poll/" + streamId);
        }

        /**
         * @param streamStore where the streams are kept
         */
        public Builder streamStore(SsfStreamStore streamStore) {
            SsfAssert.notNull(streamStore, "streamStore must not be null");
            this.streamStore = streamStore;
            return this;
        }

        /**
         * @param subjectStore where the subject registrations of the streams are kept
         */
        public Builder subjectStore(SsfStreamSubjectStore subjectStore) {
            SsfAssert.notNull(subjectStore, "subjectStore must not be null");
            this.subjectStore = subjectStore;
            return this;
        }

        /**
         * @param receiverRegistrationStore what the transmitter knows of its receivers
         */
        public Builder receiverRegistrationStore(SsfReceiverRegistrationStore receiverRegistrationStore) {
            SsfAssert.notNull(receiverRegistrationStore, "receiverRegistrationStore must not be null");
            this.receiverRegistrationStore = receiverRegistrationStore;
            return this;
        }

        /**
         * @param pollEndpoint gives the poll endpoint of a stream, by its identifier
         */
        public Builder pollEndpoint(Function<String, URI> pollEndpoint) {
            SsfAssert.notNull(pollEndpoint, "pollEndpoint must not be null");
            this.pollEndpoint = pollEndpoint;
            return this;
        }

        /**
         * @param clock the time
         */
        public Builder clock(InstantSource clock) {
            SsfAssert.notNull(clock, "clock must not be null");
            this.clock = clock;
            return this;
        }

        /**
         * @param inactivityTimeoutSeen is told the inactivity timeout of a receiver that
         * has one of its own, whenever it is read: a transmitter without a timeout for
         * all receivers starts looking for inactive streams then
         */
        public Builder inactivityTimeoutSeen(Consumer<Duration> inactivityTimeoutSeen) {
            SsfAssert.notNull(inactivityTimeoutSeen, "inactivityTimeoutSeen must not be null");
            this.inactivityTimeoutSeen = inactivityTimeoutSeen;
            return this;
        }

        /**
         * @param secretStore where the header a receiver wants on its pushes is kept,
         * {@link SsfSecretStore#plain()} by default: with the stream
         */
        public Builder secretStore(SsfSecretStore secretStore) {
            SsfAssert.notNull(secretStore, "secretStore must not be null");
            this.secretStore = secretStore;
            return this;
        }

        /**
         * @param pushEndpointPolicy says where the transmitter pushes for a receiver,
         * {@link SsfPushEndpointPolicy#standard()} by default
         */
        public Builder pushEndpointPolicy(SsfPushEndpointPolicy pushEndpointPolicy) {
            SsfAssert.notNull(pushEndpointPolicy, "pushEndpointPolicy must not be null");
            this.pushEndpointPolicy = pushEndpointPolicy;
            return this;
        }

        /**
         * @param verificationListener is told when a receiver asked for verification
         */
        public Builder verificationListener(Consumer<SsfEventStream> verificationListener) {
            SsfAssert.notNull(verificationListener, "verificationListener must not be null");
            this.verificationListener = verificationListener;
            return this;
        }

        /**
         * @param lock the lock under which streams are changed. The rules that hold
         * across the streams of a receiver, how many it has and which event types each
         * delivers, are checked and applied under it: with the streams in a database that
         * several instances share, it has to be a lock they share
         */
        public Builder lock(SsfTransmitterLock lock) {
            SsfAssert.notNull(lock, "lock must not be null");
            this.lock = lock;
            return this;
        }

        /**
         * @param metrics is told of verification requests that were refused for coming
         * too soon
         */
        public Builder metrics(SsfTransmitterMetrics metrics) {
            SsfAssert.notNull(metrics, "metrics must not be null");
            this.metrics = metrics;
            return this;
        }

        /**
         * @param subjectMapper takes a subject a receiver names to the one the
         * application publishes events about
         */
        public Builder subjectMapper(SsfSubjectMapper subjectMapper) {
            SsfAssert.notNull(subjectMapper, "subjectMapper must not be null");
            this.subjectMapper = subjectMapper;
            return this;
        }

        public DefaultSsfStreamService build() {
            return new DefaultSsfStreamService(this);
        }

    }

}
