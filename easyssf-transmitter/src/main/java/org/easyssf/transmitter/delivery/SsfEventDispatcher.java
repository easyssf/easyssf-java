package org.easyssf.transmitter.delivery;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import org.easyssf.core.SsfProfile;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifier;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.metrics.SsfTransmitterMetrics;
import org.easyssf.transmitter.observation.SsfTransmitterObservations;
import org.easyssf.transmitter.outbox.SsfOutboxListener;
import org.easyssf.transmitter.outbox.SsfOutboxSettings;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.SsfSetFactory;
import org.easyssf.transmitter.set.SsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.InMemorySsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfEventMapper;
import org.easyssf.transmitter.stream.SsfEventMappingContext;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfSecretStore;
import org.easyssf.transmitter.stream.SsfStreamDispatch;
import org.easyssf.transmitter.stream.SsfStreamEventFilter;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfSubjectMapper;
import org.easyssf.transmitter.stream.SsfSubjectMatcher;
import org.easyssf.transmitter.thread.SsfTransmitterThreads;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gets an event of a transmitter to the streams it is for: decides which streams those
 * are, makes a signed SET for each of them and hands it to the {@link SsfSetDelivery
 * delivery}, which sees that it reaches the receiver. A delivery the dispatcher made
 * itself, an outbox with the threads that push from it, is closed with it.
 *
 * <p>
 * A stream gets an event when it is not disabled, delivers the event type, is not ruled
 * out by what its receiver registered about the subject (SSF 1.0, section 8.1.3) and the
 * {@link SsfStreamEventFilter} of the application accepts it. A paused stream gets the
 * SET as well; the delivery holds it until the stream is enabled.
 */
public class SsfEventDispatcher implements SsfStreamDispatch, AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(SsfEventDispatcher.class);

    private final String issuer;

    private final boolean registeredSubjectsOnly;

    private final SsfSubjectMatcher subjectMatcher;

    private final Function<SsfEventStream, Set<String>> statusIndependentEventTypes;

    private final SsfTransmitterObservations observations;

    private final SsfSetSigner signer;

    private final SsfSetFactory setFactory;

    private final int maxSetSize;

    private final Set<SsfProfile> profiles;

    private final SsfStreamStore streamStore;

    private final SsfStreamSubjectStore subjectStore;

    private final SsfSetDelivery delivery;

    /** whether the delivery was made here and is closed with this */
    private final boolean ownsDelivery;

    private final SsfStreamEventFilter eventFilter;

    private final SsfReceiverRegistrationStore receiverRegistrations;

    private final SsfTransmitterMetrics metrics;

    private final SsfSubjectMapper subjectMapper;

    private final SsfEventMapper eventMapper;

    /**
     * how long a publisher waits itself for a change of the streams that is under way,
     * before it leaves the stream to be put right behind it
     */
    private static final Duration STREAM_LOCK_WAIT = Duration.ofSeconds(2);

    private static final Duration STREAM_LOCK_LEASE = Duration.ofSeconds(30);

    /** how long what puts streams right waits before it asks for the lock again */
    private static final Duration RECONCILE_PAUSE = Duration.ofMillis(200);

    /** how long a start that could not read the streams waits before it asks again */
    private static final Duration STREAMS_READ_PAUSE = Duration.ofSeconds(1);

    /** the lock the stream service changes the streams under */
    private final SsfTransmitterLock streamLock;

    /**
     * The streams whose SETs may not be queued as the stream is now: put right in the
     * background, see {@link #settle(SsfEventStream)}.
     */
    private final Map<Unsettled, Queued> unsettled = new ConcurrentHashMap<>();

    private final AtomicLong queuedCount = new AtomicLong();

    /** runs a task when the transaction of the calling thread has committed */
    private final Executor afterCommit;

    private final AtomicBoolean reconciling = new AtomicBoolean();

    private final ThreadFactory reconcileThreads;

    private volatile boolean closed;

    /**
     * For a subclass:
     * {@code new MyDispatcher(SsfEventDispatcher.builder(issuer, signer)...)}.
     */
    protected SsfEventDispatcher(Builder builder) {
        this.issuer = builder.issuer;
        this.registeredSubjectsOnly = builder.registeredSubjectsOnly;
        this.subjectMatcher = builder.subjectMatcher;
        this.statusIndependentEventTypes = builder.statusIndependentEventTypes;
        this.observations = builder.observations;
        this.signer = builder.signer;
        this.setFactory = builder.setFactory;
        this.maxSetSize = builder.maxSetSize;
        this.profiles = builder.profiles;
        this.streamStore = builder.streamStore;
        this.subjectStore = builder.subjectStore;
        this.eventFilter = builder.eventFilter;
        this.receiverRegistrations = builder.receiverRegistrationStore;
        this.metrics = builder.metrics;
        this.subjectMapper = builder.subjectMapper;
        this.eventMapper = builder.eventMapper;
        this.streamLock = (builder.lock != null) ? builder.lock : SsfTransmitterLock.local();
        this.reconcileThreads = builder.threads.streamReconciler(builder.issuer);
        this.afterCommit = (builder.afterCommit != null) ? builder.afterCommit : Runnable::run;
        this.ownsDelivery = builder.delivery == null;
        this.delivery = (builder.delivery != null) ? builder.delivery : builder.outboxDelivery();
    }

    /**
     * @param issuer the issuer of the transmitter whose events are dispatched
     * @param signer signs the SETs
     */
    public static Builder builder(String issuer, SsfSetSigner signer) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(signer, "signer must not be null");
        return new Builder(issuer, signer);
    }

    /**
     * Dispatches an event to every stream of the transmitter it is for. Each gets a SET
     * of its own, with the audience of the stream; all carry one {@code txn}.
     * @param eventType the event type (alias or URI)
     * @param subject the subject of the event
     * @param payload the event payload, may be {@code null}
     * @return the {@code jti}s of the SETs that were queued, empty if the event is for no
     * stream
     */
    public List<String> dispatch(String eventType, SsfSubject subject, Map<String, Object> payload) {
        return dispatch(eventType, subject, payload, null);
    }

    /**
     * Dispatches an event that may be dispatched more than once, under a key that names
     * what happened. The SET of a stream gets a {@code jti} made of that key, the event
     * type and the stream, so the same event is the same SET every time: the outbox takes
     * it once, for as long as it keeps the entry. A receiver that is handed it again
     * later, or by a delivery that is no outbox, is handed a SET it had before, which a
     * transmitter may do (RFC 8935, section 2; RFC 8936, section 2.4) and a receiver
     * tells by the {@code jti} (RFC 8417, section 2.2).
     * @param eventType the event type (alias or URI)
     * @param subject the subject of the event
     * @param payload the event payload, may be {@code null}
     * @param idempotencyKey names the event for this transmitter, the same whenever the
     * same event is dispatched; {@code null} for an event that is dispatched once
     * @return the {@code jti}s of the SETs of the event, the same as the first time,
     * empty if the event is for no stream
     */
    public List<String> dispatch(String eventType, SsfSubject subject, Map<String, Object> payload,
            String idempotencyKey) {
        return dispatch(eventType, subject, payload, idempotencyKey, null);
    }

    /**
     * Dispatches an event whose SETs carry a {@code txn} of the application: the same as
     * the SETs of other events that came of the same occurrence (RFC 8417, section 2.2).
     * @param idempotencyKey names the event for this transmitter, {@code null} for an
     * event that is dispatched once, see
     * {@link #dispatch(String, SsfSubject, Map, String)}
     * @param transactionId the {@code txn} of the SETs, {@code null} for one the
     * {@link SsfSetFactory#newTransactionId() factory} makes
     * @return the {@code jti}s of the SETs of the event, empty if the event is for no
     * stream
     */
    public List<String> dispatch(String eventType, SsfSubject subject, Map<String, Object> payload,
            String idempotencyKey, String transactionId) {
        SsfAssert.hasText(eventType, "eventType must not be empty");
        SsfAssert.isTrue(transactionId == null || !transactionId.isBlank(), "transactionId must not be empty");
        SsfAssert.isTrue(idempotencyKey == null || !idempotencyKey.isBlank(), "idempotencyKey must not be empty");
        SsfAssert.isTrue(subject != null && !subject.isEmpty(), "subject must not be empty");
        String resolved = SsfEventTypes.resolve(eventType);
        return this.observations.publish(new SsfTransmitterObservations.Publication(this.issuer, resolved),
                () -> dispatchResolved(resolved, subject, payload, idempotencyKey, transactionId));
    }

    private List<String> dispatchResolved(String resolved, SsfSubject subject, Map<String, Object> payload,
            String idempotencyKey, String transactionId) {
        String txn = (transactionId != null) ? transactionId : this.setFactory.newTransactionId();
        List<String> jtis = new ArrayList<>();
        dispatchResolved(resolved, subject, payload, idempotencyKey, txn, jtis);
        String alias = SsfEventTypes.aliasOf(resolved);
        logger.debug(((alias != null) ? alias : resolved) + ": queued for " + jtis.size() + " stream(s)");
        return jtis;
    }

    private void dispatchResolved(String resolved, SsfSubject subject, Map<String, Object> payload,
            String idempotencyKey, String txn, List<String> jtis) {
        for (SsfEventStream stream : streamsFor(resolved, subject)) {
            SsfEventMappingContext context = SsfEventMappingContext.of(stream, resolved, subject,
                    () -> this.receiverRegistrations.findByName(this.issuer, stream.receiver()), this.subjectMapper);
            // the subject as this receiver knows it
            Map<String, Object> subjectId = this.subjectMapper.toReceiver(context, subject);
            if (subjectId == null || subjectId.isEmpty()) {
                this.metrics.eventSuppressed(this.issuer, stream.receiver(),
                        SsfTransmitterMetrics.SuppressReason.SUBJECT);
                continue;
            }
            // and what the event says besides, as this receiver gets it
            Map<String, Object> mapped = this.eventMapper.toReceiver(context, (payload != null) ? payload : Map.of());
            if (mapped == null) {
                this.metrics.eventSuppressed(this.issuer, stream.receiver(),
                        SsfTransmitterMetrics.SuppressReason.FILTER);
                continue;
            }
            String jti = (idempotencyKey != null) ? jti(stream, resolved, idempotencyKey) : null;
            if (jti != null && this.delivery.hasTaken(stream, jti)) {
                // the SET it was the first time: nothing to sign, and no second event
                this.metrics.eventSuppressed(this.issuer, stream.receiver(),
                        SsfTransmitterMetrics.SuppressReason.DUPLICATE);
                jtis.add(jti);
                continue;
            }
            jtis.add(enqueue(stream, resolved, subjectId, mapped, txn, jti, context.receiverRegistration(), null));
        }
    }

    /**
     * Dispatches an event to one stream, whatever its receiver registered and whatever
     * the filter says: an event about the stream itself, such as a verification event
     * (SSF 1.0, section 8.1.4.1). A disabled stream gets the event that says so and,
     * unless the transmitter holds it back, a verification event; nothing else.
     * @param stream the stream
     * @param eventType the event type (alias or URI)
     * @param subjectId the subject identifier of the SET
     * @param payload the event payload, may be {@code null}
     * @return the {@code jti} of the SET that was queued, {@code null} if the stream is
     * disabled and does not get the event
     */
    @Override
    public String dispatch(SsfEventStream stream, String eventType, Map<String, Object> subjectId,
            Map<String, Object> payload) {
        return dispatch(stream, eventType, subjectId, payload, null);
    }

    /**
     * Dispatches an event to one stream that is to be pushed a little later, see
     * {@link #dispatch(SsfEventStream, String, Map, Map)}.
     * @param delay how long to wait before the SET is pushed, {@code null} or zero for
     * not at all
     */
    @Override
    public String dispatch(SsfEventStream stream, String eventType, Map<String, Object> subjectId,
            Map<String, Object> payload, Duration delay) {
        SsfAssert.notNull(stream, "stream must not be null");
        String resolved = SsfEventTypes.resolve(eventType);
        // a disabled stream gets nothing, but for the event that says it was disabled
        // and a verification event that is sent whatever the status
        if (stream.isDisabled() && !this.statusIndependentEventTypes.apply(stream).contains(resolved)) {
            return null;
        }
        if (SsfEventTypes.SSF_STREAM_VERIFICATION.equals(resolved)) {
            this.metrics.verificationRequested(this.issuer, stream.receiver());
        }
        return enqueue(stream, resolved, subjectId, payload, this.setFactory.newTransactionId(), null,
                this.receiverRegistrations.findByName(this.issuer, stream.receiver()), delay);
    }

    /**
     * Tells the delivery that the status or the delivery of a stream changed: what waits
     * for a paused stream is held, for an enabled one delivered, and for a disabled one
     * dropped, as a disabled stream does not keep events for later (SSF 1.0, section
     * 8.1.2).
     */
    @Override
    public void streamChanged(SsfEventStream stream) {
        this.delivery.streamChanged(stream);
    }

    /**
     * Tells the delivery that something is due before its time, see
     * {@link SsfSetDelivery#wake()}.
     */
    public void wake() {
        this.delivery.wake();
    }

    /**
     * Tells the delivery that a stream was deleted: what waits for it is dropped.
     */
    @Override
    public void streamDeleted(SsfEventStream stream) {
        this.delivery.streamDeleted(stream);
    }

    /**
     * Stops delivering, if the delivery is the dispatcher's own. What waits for delivery
     * stays where it is kept.
     */
    @Override
    public void close() {
        this.closed = true;
        if (this.ownsDelivery) {
            this.delivery.close();
        }
    }

    /**
     * The streams an event about a subject is for.
     * @param eventType the event type, as a URI
     * @param subject the subject of the event
     */
    protected List<SsfEventStream> streamsFor(String eventType, SsfSubject subject) {
        // SSF 1.0, section 7.1: a stream gets the events of the subjects it follows, or
        // of all but the ones its receiver removed; either is found from the subject
        List<Map<String, Object>> matching = matching(subject);
        // and what the application says stands for the subject
        List<Map<String, Object>> standingFor = this.subjectMatcher.standingFor(subject);
        if (standingFor != null) {
            matching.addAll(standingFor);
        }
        Set<String> registered = this.subjectStore.findStreams(this.issuer, matching, this.registeredSubjectsOnly
                ? SsfStreamSubjectStore.Kind.FOLLOWED : SsfStreamSubjectStore.Kind.EXCLUDED);
        List<SsfEventStream> streams = new ArrayList<>();
        for (SsfEventStream stream : this.streamStore.findAll(this.issuer)) {
            SsfTransmitterMetrics.SuppressReason suppressed = null;
            if (stream.isDisabled()) {
                suppressed = SsfTransmitterMetrics.SuppressReason.STREAM_DISABLED;
            }
            else if (!stream.configuration().eventsDelivered().contains(eventType)) {
                suppressed = SsfTransmitterMetrics.SuppressReason.EVENT_NOT_REQUESTED;
            }
            else if (registered.contains(stream.streamId()) != this.registeredSubjectsOnly) {
                suppressed = SsfTransmitterMetrics.SuppressReason.SUBJECT;
            }
            else if (!this.eventFilter.accepts(stream, eventType, subject)) {
                suppressed = SsfTransmitterMetrics.SuppressReason.FILTER;
            }
            if (suppressed == null) {
                streams.add(stream);
            }
            else {
                this.metrics.eventSuppressed(this.issuer, stream.receiver(), suppressed);
            }
        }
        return streams;
    }

    private String enqueue(SsfEventStream stream, String eventType, Map<String, Object> subjectId,
            Map<String, Object> payload, String txn, String jti, Optional<SsfReceiverRegistration> registration,
            Duration delay) {
        // a receiver of the drafts gets a SET of the shape it knows, from a transmitter
        // that speaks the drafts: one of SSF 1.0 alone sends no SET without sub_id,
        // whatever the registration of the receiver says
        SsfProfile profile = registration.map(SsfReceiverRegistration::profile)
            .filter(this.profiles::contains)
            .orElse(SsfProfile.SSF_1_0);
        SsfEventToken token = this.setFactory.create(profile, this.issuer, stream.configuration().audience(), eventType,
                subjectId, payload, txn, jti);
        String encoded = this.signer.sign(token.claims());
        // a JWS in compact serialization is ASCII: its length is its size in bytes
        if (encoded.length() > this.maxSetSize) {
            this.metrics.eventSuppressed(this.issuer, stream.receiver(),
                    SsfTransmitterMetrics.SuppressReason.TOO_LARGE);
            throw new IllegalArgumentException("The SET of the event " + eventType + " for the stream "
                    + stream.streamId() + " is " + encoded.length() + " bytes, more than the " + this.maxSetSize
                    + " a SET of this transmitter may be (maxSetSize)");
        }
        if (this.delivery.deliver(stream, token.jti(), eventType, encoded, delay)) {
            this.metrics.eventQueued(this.issuer, stream.receiver(), stream.isPush() ? "push" : "poll", eventType);
            settle(stream);
        }
        else {
            // published at the same moment under the same key: the stream has the SET
            this.metrics.eventSuppressed(this.issuer, stream.receiver(),
                    SsfTransmitterMetrics.SuppressReason.DUPLICATE);
        }
        return token.jti();
    }

    /**
     * A SET is queued by what the stream was when the event was published: held for a
     * paused stream, due for an enabled one. If the status of the stream was changed
     * between that look and the SET being queued, the change did not see the SET: a
     * stream that was enabled released what was held before this one was, and it would
     * wait for good. So the stream is read once more after its SET is queued, and the
     * delivery is told if it is another than it was. A change that comes after this look
     * finds the SET itself.
     *
     * <p>
     * The delivery is told under the lock the streams are changed under, and of the
     * stream as it is then. What it does is for all that waits for the stream: told of a
     * stream that was disabled when it was read and is enabled again by now, it would
     * drop what was published since.
     *
     * <p>
     * A SET the outbox has taken is published, whatever comes after: a publisher that
     * cannot have the lock within a moment, is interrupted, or cannot read the stream
     * does not fail and takes nothing back. Its stream is put right behind it, by a
     * thread that tries until it has done it, see {@link #reconcileStreams()} for what a
     * node that stops in between leaves.
     *
     * <p>
     * A SET that is published in a transaction is there for others when the transaction
     * has committed, and so is the look at its stream: before, a change of the stream
     * does not see the SET, and what puts the stream right in the background does not
     * either. The look is then left to the background, which reads with a connection of
     * its own what is committed.
     */
    private void settle(SsfEventStream queuedFor) {
        // whether the task runs here and now, or later when a transaction has committed
        AtomicBoolean now = new AtomicBoolean(true);
        try {
            this.afterCommit.execute(() -> {
                if (now.get()) {
                    settleNow(queuedFor);
                }
                else {
                    reconcileLater(queuedFor, false);
                }
            });
        }
        catch (RuntimeException ex) {
            logger.warn("Could not see what became of the stream " + queuedFor.streamId() + " after a SET was queued "
                    + "for it, which is tried again: " + SsfUris.reasonOf(ex));
            reconcileLater(queuedFor, true);
        }
        finally {
            now.set(false);
        }
    }

    private void settleNow(SsfEventStream queuedFor) {
        try {
            if (!changedSince(queuedFor, this.streamStore.find(this.issuer, queuedFor.streamId()))) {
                return;
            }
            if (!reconcile(queuedFor, STREAM_LOCK_WAIT)) {
                reconcileLater(queuedFor, true);
            }
        }
        catch (RuntimeException ex) {
            // the SET is published: the publisher is not told of a store that is away
            // for a moment, as publishing again would find the SET and look no further
            logger.warn("Could not see what became of the stream " + queuedFor.streamId() + " after a SET was queued "
                    + "for it, which is tried again: " + SsfUris.reasonOf(ex));
            reconcileLater(queuedFor, true);
        }
    }

    /**
     * Has the delivery told of every stream of the transmitter as it is now, so that what
     * waits for a stream waits as the stream says: held for a paused one, due for an
     * enabled one, and not at all for a disabled one. In the background, stream by
     * stream, each under the lock the streams are changed under.
     *
     * <p>
     * For when a transmitter starts: a node that stopped between queueing a SET and
     * looking at its stream again may have left a SET that is queued for what the stream
     * was. The transmitter calls this when it is built. If the streams cannot be read
     * then, they are asked for again until they can.
     */
    public void reconcileStreams() {
        // read here and not in the background: the streams there are now, and none that
        // is created a moment later, which the delivery was told of as it was created.
        // They are put right in the background
        List<SsfEventStream> streams;
        try {
            streams = this.streamStore.findAll(this.issuer);
        }
        catch (RuntimeException ex) {
            logger.warn("Could not read the streams of " + this.issuer + " to see what waits for them, which is "
                    + "tried again: " + SsfUris.reasonOf(ex));
            this.reconcileThreads.newThread(this::reconcileStreamsLater).start();
            return;
        }
        streams.forEach((stream) -> reconcileLater(stream, true));
    }

    /**
     * The store was away when the transmitter started: asked until it answers.
     */
    private void reconcileStreamsLater() {
        try {
            while (!this.closed) {
                Thread.sleep(STREAMS_READ_PAUSE.toMillis());
                try {
                    this.streamStore.findAll(this.issuer).forEach((stream) -> reconcileLater(stream, true));
                    return;
                }
                catch (RuntimeException ex) {
                    logger.debug("Could not read the streams of " + this.issuer + ": " + SsfUris.reasonOf(ex));
                }
            }
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * @param whatever whether the delivery is told of the stream whatever it is now, and
     * not only if it is another than the SET was queued for
     */
    private void reconcileLater(SsfEventStream stream, boolean whatever) {
        if (this.closed) {
            return;
        }
        // one entry for all that was queued for the stream as it was then; with a number,
        // so that one that comes while the entry is looked at is not removed with it
        this.unsettled.put(new Unsettled(stream.streamId(), stream.status().status(), stream.isPush(), whatever),
                new Queued(stream, this.queuedCount.incrementAndGet()));
        if (this.reconciling.compareAndSet(false, true)) {
            this.reconcileThreads.newThread(this::reconcileUnsettled).start();
        }
    }

    private void reconcileUnsettled() {
        try {
            while (!this.closed && !this.unsettled.isEmpty()) {
                for (Map.Entry<Unsettled, Queued> entry : this.unsettled.entrySet()) {
                    SsfEventStream stream = entry.getValue().stream();
                    try {
                        boolean asItIs = !entry.getKey().whatever()
                                && !changedSince(stream, this.streamStore.find(this.issuer, stream.streamId()));
                        if (asItIs || reconcile(stream, Duration.ZERO)) {
                            this.unsettled.remove(entry.getKey(), entry.getValue());
                        }
                    }
                    catch (RuntimeException ex) {
                        // the store is away: tried again
                        logger.warn("Could not see what waits for the stream " + stream.streamId() + ": "
                                + SsfUris.reasonOf(ex));
                    }
                }
                if (!this.unsettled.isEmpty()) {
                    Thread.sleep(RECONCILE_PAUSE.toMillis());
                }
            }
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        finally {
            this.reconciling.set(false);
        }
        // one that came while this was ending
        if (!this.closed && !this.unsettled.isEmpty() && !Thread.currentThread().isInterrupted()
                && this.reconciling.compareAndSet(false, true)) {
            reconcileUnsettled();
        }
    }

    /**
     * Tells the delivery of a stream as it is now, under the lock of the streams.
     * @param stream the stream as it was last known, for one that is gone
     * @param wait how long to wait for the lock
     * @return whether the delivery was told; {@code false} if the lock was not to be had
     */
    private boolean reconcile(SsfEventStream stream, Duration wait) {
        String name = SsfTransmitterLock.streamsOf(this.issuer);
        String holder = UUID.randomUUID().toString();
        long deadline = System.nanoTime() + wait.toNanos();
        while (!this.streamLock.tryAcquire(name, holder, STREAM_LOCK_LEASE)) {
            if (System.nanoTime() >= deadline || !pause()) {
                return false;
            }
        }
        try {
            Optional<SsfEventStream> current = this.streamStore.find(this.issuer, stream.streamId());
            if (current.isEmpty()) {
                this.delivery.streamDeleted(stream);
            }
            else {
                this.delivery.streamChanged(current.get());
            }
            return true;
        }
        finally {
            this.streamLock.release(name, holder);
        }
    }

    /**
     * What a SET was queued for: a stream as it was then.
     */
    private record Unsettled(
            String streamId,
            String status,
            boolean push,
            boolean whatever
    ) {
    }

    private record Queued(
            SsfEventStream stream,
            long number
    ) {
    }

    private static boolean changedSince(SsfEventStream queuedFor, Optional<SsfEventStream> current) {
        return current.isEmpty() || !current.get().status().status().equals(queuedFor.status().status())
                || current.get().isPush() != queuedFor.isPush();
    }

    private static boolean pause() {
        try {
            Thread.sleep(20);
            return true;
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * The {@code jti} of the SET a stream gets for an event with an idempotency key: the
     * same for the same key, event type and stream, and another for every other stream,
     * as a {@code jti} is unique for its issuer (RFC 7519, section 4.1.7). The SHA-256 of
     * the three in hexadecimal, so that nothing of the key can be read from it.
     */
    static String jti(SsfEventStream stream, String eventType, String idempotencyKey) {
        StringBuilder input = new StringBuilder();
        for (String part : List.of(stream.streamId(), eventType, idempotencyKey)) {
            // with its length, so that no two lists of parts make the same input
            input.append(part.length()).append(':').append(part);
        }
        try {
            return HexFormat.of()
                .formatHex(
                        MessageDigest.getInstance("SHA-256").digest(input.toString().getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * The subjects a registration may be about for it to count for an event about the
     * given one, a simplified subject matching (SSF 1.0, section 8.1.3.1): the subject
     * itself, each member of a complex subject by itself, and every complex subject made
     * of some of its members, as members a stream's subject leaves out match anything.
     * The store is asked for these as they are, so that it never has to compare: a
     * complex subject has seven members at most, which makes 127 combinations.
     */
    static List<Map<String, Object>> matching(SsfSubject subject) {
        List<Map<String, Object>> matching = new ArrayList<>();
        matching.add(subject.raw());
        List<Map.Entry<String, SsfSubjectIdentifier>> members = List.copyOf(subject.members().entrySet());
        for (int combination = 1; combination < (1 << members.size()); combination++) {
            Map<String, Map<String, Object>> chosen = new LinkedHashMap<>();
            for (int member = 0; member < members.size(); member++) {
                if ((combination & (1 << member)) != 0) {
                    chosen.put(members.get(member).getKey(), members.get(member).getValue().claims());
                }
            }
            if (chosen.size() == 1) {
                matching.add(chosen.values().iterator().next());
            }
            matching.add(SsfSubjectIdentifiers.complex(chosen));
        }
        return matching;
    }

    /**
     * Builds an {@link SsfEventDispatcher}. What it is not given keeps streams, subjects
     * and SETs in memory.
     */
    public static final class Builder {

        private final String issuer;

        private final SsfSetSigner signer;

        private boolean registeredSubjectsOnly;

        private SsfSubjectMatcher subjectMatcher = SsfSubjectMatcher.EXACT;

        private Function<SsfEventStream, Set<String>> statusIndependentEventTypes = (stream) -> SsfTransmitterSettings
            .statusIndependentEventTypes(false);

        private Function<SsfEventStream, Optional<String>> pushEndpointRefusal = (stream) -> Optional.empty();

        private SsfSecretStore secretStore = SsfSecretStore.plain();

        private SsfTransmitterObservations observations = SsfTransmitterObservations.NOOP;

        private SsfSetFactory setFactory = new SsfSetFactory();

        private int maxSetSize = SsfTransmitterSettings.DEFAULT_MAX_SET_SIZE;

        private Set<SsfProfile> profiles = Set.of(SsfProfile.SSF_1_0);

        private SsfStreamStore streamStore = new InMemorySsfStreamStore();

        private SsfStreamSubjectStore subjectStore = new InMemorySsfStreamSubjectStore();

        private SsfSetDelivery delivery;

        private SsfOutboxStore outboxStore;

        private SsfSetPusher pusher;

        private Executor pushExecutor;

        private SsfTransmitterThreads threads = SsfTransmitterThreads.DEFAULTS;

        private InstantSource clock = InstantSource.system();

        private SsfOutboxSettings pushSettings;

        private SsfOutboxSettings pollSettings;

        private SsfOutboxListener outboxListener;

        private SsfTransmitterLock lock;

        private Executor afterCommit;

        private SsfTransmitterMetrics metrics = SsfTransmitterMetrics.NOOP;

        private SsfSubjectMapper subjectMapper = SsfSubjectMapper.IDENTITY;

        private SsfEventMapper eventMapper = SsfEventMapper.IDENTITY;

        private SsfStreamEventFilter eventFilter = SsfStreamEventFilter.ACCEPT_ALL;

        private SsfReceiverRegistrationStore receiverRegistrationStore = new InMemorySsfReceiverRegistrationStore();

        private Builder(String issuer, SsfSetSigner signer) {
            this.issuer = issuer;
            this.signer = signer;
        }

        /**
         * @param registeredSubjectsOnly whether a stream gets the events of the subjects
         * registered with it only ({@code default_subjects} {@code NONE}); otherwise it
         * gets all but the ones its receiver removed
         */
        public Builder registeredSubjectsOnly(boolean registeredSubjectsOnly) {
            this.registeredSubjectsOnly = registeredSubjectsOnly;
            return this;
        }

        /**
         * @param subjectMatcher says which subjects a receiver may have registered that
         * stand for the subject of an event besides itself; none by default, which is the
         * subject matching of SSF 1.0, section 8.1.3.1
         */
        public Builder subjectMatcher(SsfSubjectMatcher subjectMatcher) {
            SsfAssert.notNull(subjectMatcher, "subjectMatcher must not be null");
            this.subjectMatcher = subjectMatcher;
            return this;
        }

        public Builder setFactory(SsfSetFactory setFactory) {
            SsfAssert.notNull(setFactory, "setFactory must not be null");
            this.setFactory = setFactory;
            return this;
        }

        /**
         * @param profiles the versions of the protocol the transmitter speaks, see
         * {@link SsfTransmitterSettings#profiles()}; SSF 1.0 alone by default. A receiver
         * that is registered with a profile the transmitter does not speak gets its SETs
         * in the shape of SSF 1.0
         */
        public Builder profiles(Collection<SsfProfile> profiles) {
            SsfAssert.notNull(profiles, "profiles must not be null");
            this.profiles = Set.copyOf(profiles);
            return this;
        }

        /**
         * @param maxSetSize how large a signed SET may be, in bytes, see
         * {@link SsfTransmitterSettings#maxSetSize()}
         */
        public Builder maxSetSize(int maxSetSize) {
            SsfAssert.isTrue(maxSetSize > 0, "maxSetSize must be positive");
            this.maxSetSize = maxSetSize;
            return this;
        }

        public Builder streamStore(SsfStreamStore streamStore) {
            SsfAssert.notNull(streamStore, "streamStore must not be null");
            this.streamStore = streamStore;
            return this;
        }

        public Builder subjectStore(SsfStreamSubjectStore subjectStore) {
            SsfAssert.notNull(subjectStore, "subjectStore must not be null");
            this.subjectStore = subjectStore;
            return this;
        }

        /**
         * @param delivery sees that the signed SETs reach their receivers, in place of
         * the outbox the builder makes; the outbox, pusher, push executor and clock of
         * this builder are not used then. It is the caller's and not closed with the
         * dispatcher.
         */
        public Builder delivery(SsfSetDelivery delivery) {
            SsfAssert.notNull(delivery, "delivery must not be null");
            this.delivery = delivery;
            return this;
        }

        /**
         * @param outboxStore where the SETs wait for delivery, in memory by default
         */
        public Builder outboxStore(SsfOutboxStore outboxStore) {
            SsfAssert.notNull(outboxStore, "outboxStore must not be null");
            this.outboxStore = outboxStore;
            return this;
        }

        /**
         * @param pushSettings how pushed SETs are drained from the outbox: attempts,
         * backoff, retention. Whatever issuer they name, the dispatcher drains the
         * entries of its own
         */
        public Builder pushSettings(SsfOutboxSettings pushSettings) {
            SsfAssert.notNull(pushSettings, "pushSettings must not be null");
            this.pushSettings = pushSettings;
            return this;
        }

        /**
         * @param pollSettings how long SETs wait in the outbox to be fetched and how long
         * they are kept
         */
        public Builder pollSettings(SsfOutboxSettings pollSettings) {
            SsfAssert.notNull(pollSettings, "pollSettings must not be null");
            this.pollSettings = pollSettings;
            return this;
        }

        /**
         * @param outboxListener is told what was delivered, tried again, put off and
         * given up
         */
        public Builder outboxListener(SsfOutboxListener outboxListener) {
            SsfAssert.notNull(outboxListener, "outboxListener must not be null");
            this.outboxListener = outboxListener;
            return this;
        }

        /**
         * @param subjectMapper says how each receiver knows the subject of an event: the
         * subject identifier of its SET. By default every receiver gets the subject as it
         * was published
         */
        public Builder subjectMapper(SsfSubjectMapper subjectMapper) {
            SsfAssert.notNull(subjectMapper, "subjectMapper must not be null");
            this.subjectMapper = subjectMapper;
            return this;
        }

        /**
         * @param eventMapper says what the payload of an event is for each receiver, a
         * subject inside it for example. By default every receiver gets the payload as it
         * was published
         */
        public Builder eventMapper(SsfEventMapper eventMapper) {
            SsfAssert.notNull(eventMapper, "eventMapper must not be null");
            this.eventMapper = eventMapper;
            return this;
        }

        /**
         * @param metrics is told which streams got an event and which did not, and what
         * became of the SETs
         */
        public Builder metrics(SsfTransmitterMetrics metrics) {
            SsfAssert.notNull(metrics, "metrics must not be null");
            this.metrics = metrics;
            return this;
        }

        /**
         * @param afterCommit runs a task when the transaction of the calling thread has
         * committed, and at once if there is none: with it a SET that was queued in a
         * transaction is pushed right after the commit, and its stream looked at again
         * then, see {@link SsfEventDispatcher}. An application that publishes in
         * transactions has to set it: without, a stream whose status changes while such a
         * transaction is open may keep its SET waiting as the stream was
         */
        public Builder afterCommit(Executor afterCommit) {
            SsfAssert.notNull(afterCommit, "afterCommit must not be null");
            this.afterCommit = afterCommit;
            return this;
        }

        /**
         * @param lock keeps the nodes that drain one outbox from claiming at the same
         * instant; needed as soon as the outbox is a database several nodes share. It has
         * to be the lock of the stream service too: the dispatcher takes it to see what
         * became of a stream that was changed while a SET was queued for it
         */
        public Builder lock(SsfTransmitterLock lock) {
            SsfAssert.notNull(lock, "lock must not be null");
            this.lock = lock;
            return this;
        }

        /**
         * @param clock tells the delivery the time, for a test that lets it pass
         */
        public Builder clock(InstantSource clock) {
            SsfAssert.notNull(clock, "clock must not be null");
            this.clock = clock;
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
         * @param pushExecutor the executor SETs are pushed on, one virtual thread per
         * task by default. An executor that is given is not closed with the dispatcher.
         */
        public Builder pushExecutor(Executor pushExecutor) {
            SsfAssert.notNull(pushExecutor, "pushExecutor must not be null");
            this.pushExecutor = pushExecutor;
            return this;
        }

        /**
         * @param threads where the threads of the outbox the builder makes come from,
         * virtual threads by default
         */
        public Builder threads(SsfTransmitterThreads threads) {
            SsfAssert.notNull(threads, "threads must not be null");
            this.threads = threads;
            return this;
        }

        /**
         * @param receiverRegistrationStore what is known of the receivers: the profile of
         * a receiver decides the shape of its SETs. Without it every receiver gets SETs
         * of SSF 1.0
         */
        public Builder receiverRegistrationStore(SsfReceiverRegistrationStore receiverRegistrationStore) {
            SsfAssert.notNull(receiverRegistrationStore, "receiverRegistrationStore must not be null");
            this.receiverRegistrationStore = receiverRegistrationStore;
            return this;
        }

        public Builder eventFilter(SsfStreamEventFilter eventFilter) {
            SsfAssert.notNull(eventFilter, "eventFilter must not be null");
            this.eventFilter = eventFilter;
            return this;
        }

        /**
         * @param statusIndependentEventTypes the event types a paused and a disabled
         * stream get too, see
         * {@link SsfTransmitterSettings#statusIndependentEventTypes(boolean)}; by default
         * the stream updated event
         */
        public Builder statusIndependentEventTypes(Collection<String> statusIndependentEventTypes) {
            SsfAssert.notNull(statusIndependentEventTypes, "statusIndependentEventTypes must not be null");
            Set<String> same = Set.copyOf(statusIndependentEventTypes);
            return statusIndependentEventTypes((stream) -> same);
        }

        /**
         * @param statusIndependentEventTypes the event types a stream gets also while it
         * is paused or disabled, which the registration of its receiver may say. It is
         * asked for a stream that is not enabled, and for a SET that was queued before
         * its stream was last disabled
         */
        public Builder statusIndependentEventTypes(Function<SsfEventStream, Set<String>> statusIndependentEventTypes) {
            SsfAssert.notNull(statusIndependentEventTypes, "statusIndependentEventTypes must not be null");
            this.statusIndependentEventTypes = statusIndependentEventTypes;
            return this;
        }

        /**
         * @param observations is told of every publication, of the SETs queued for it and
         * of their pushes, for a tracer; nothing by default. A delivery of the
         * application does not hear of it
         */
        public Builder observations(SsfTransmitterObservations observations) {
            SsfAssert.notNull(observations, "observations must not be null");
            this.observations = observations;
            return this;
        }

        /**
         * @param secretStore where the header a receiver wants on its pushes is kept,
         * asked right before every push; {@link SsfSecretStore#plain()} by default. A
         * delivery of the application does not hear of it
         */
        public Builder secretStore(SsfSecretStore secretStore) {
            SsfAssert.notNull(secretStore, "secretStore must not be null");
            this.secretStore = secretStore;
            return this;
        }

        /**
         * @param pushEndpointRefusal why the transmitter does not push to the endpoint of
         * a stream, empty if it does: asked right before every push. By default every
         * endpoint is pushed to. A delivery of the application does not hear of it
         */
        public Builder pushEndpointRefusal(Function<SsfEventStream, Optional<String>> pushEndpointRefusal) {
            SsfAssert.notNull(pushEndpointRefusal, "pushEndpointRefusal must not be null");
            this.pushEndpointRefusal = pushEndpointRefusal;
            return this;
        }

        private SsfOutboxSetDelivery outboxDelivery() {
            // an outbox may be shared by the transmitters of an application, each with
            // streams of its own: this one drains what is its issuer's
            SsfOutboxSetDelivery.Builder outbox = SsfOutboxSetDelivery.builder(this.streamStore)
                .statusIndependentEventTypes(this.statusIndependentEventTypes)
                .pushEndpointRefusal(this.pushEndpointRefusal)
                .secretStore(this.secretStore)
                .observations(this.observations)
                .receiverRegistrationStore(this.receiverRegistrationStore)
                .clock(this.clock)
                .metrics(this.metrics);
            if (this.pushSettings != null) {
                outbox.pushSettings(this.pushSettings);
            }
            if (this.pollSettings != null) {
                outbox.pollSettings(this.pollSettings);
            }
            if (this.outboxListener != null) {
                outbox.listener(this.outboxListener);
            }
            if (this.lock != null) {
                outbox.lock(this.lock);
            }
            if (this.afterCommit != null) {
                outbox.afterCommit(this.afterCommit);
            }
            outbox.issuer(this.issuer);
            if (this.outboxStore != null) {
                outbox.store(this.outboxStore);
            }
            if (this.pusher != null) {
                outbox.pusher(this.pusher);
            }
            outbox.threads(this.threads);
            if (this.pushExecutor != null) {
                outbox.executor(this.pushExecutor);
            }
            return outbox.build();
        }

        public SsfEventDispatcher build() {
            return new SsfEventDispatcher(this);
        }

    }

}
