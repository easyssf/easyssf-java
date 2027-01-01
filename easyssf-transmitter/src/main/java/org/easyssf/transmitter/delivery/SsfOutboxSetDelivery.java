package org.easyssf.transmitter.delivery;

import java.time.Duration;
import java.time.InstantSource;
import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.delivery.push.JdkSsfSetPusher;
import org.easyssf.transmitter.delivery.push.SsfPushDeliveryHandler;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.metrics.SsfTransmitterMetrics;
import org.easyssf.transmitter.observation.SsfTransmitterObservations;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxDrainer;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxListener;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.outbox.SsfOutboxSetMetadata;
import org.easyssf.transmitter.outbox.SsfOutboxSettings;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfSecretStore;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.thread.SsfTransmitterThreads;

/**
 * Delivers SETs through an {@link SsfOutboxStore outbox}. A SET becomes an entry owned by
 * its stream, of the kind {@link SsfOutboxKinds#PUSH} or {@link SsfOutboxKinds#POLL}
 * after the delivery method of the stream. Pushed entries are delivered by a
 * {@link SsfOutboxDrainer drainer} this owns, at once and again after a failure; polled
 * entries wait for the receiver to fetch and acknowledge them, see
 * {@link org.easyssf.transmitter.delivery.poll.DefaultSsfPollService}. A second drainer
 * gives up polled entries nobody fetched in time and removes the acknowledged ones.
 *
 * <p>
 * What waits for a paused stream is held and released when the stream is enabled; what
 * waits for a disabled or deleted one is removed (SSF 1.0, section 8.1.2).
 *
 * <p>
 * With {@code pushDrainerEnabled(false)} nothing is pushed from here: the entries are
 * written and something else carries them on, change data capture on the table of the
 * outbox for example.
 */
public class SsfOutboxSetDelivery implements SsfSetDelivery {

    private final SsfOutboxStore store;

    private final SsfOutboxDrainer pushDrainer;

    private final SsfOutboxDrainer pollDrainer;

    private final Executor afterCommit;

    private final Function<SsfEventStream, Set<String>> statusIndependentEventTypes;

    private final SsfTransmitterObservations observations;

    private final InstantSource clock;

    private final SsfStreamStore streamStore;

    private final SsfTransmitterLock streamLock;

    /**
     * how long the lock of the streams is held at most while what waits for a stream is
     * handed over
     */
    private static final Duration STREAM_LOCK_LEASE = Duration.ofSeconds(30);

    /**
     * A delivery that is not started: {@link Builder#build()} starts the one it built,
     * and a subclass that is made without it calls {@link #start()} once it is complete.
     */
    protected SsfOutboxSetDelivery(Builder builder) {
        this.store = builder.store;
        this.clock = builder.clock;
        this.statusIndependentEventTypes = builder.statusIndependentEventTypes;
        this.observations = builder.observations;
        this.streamStore = builder.streamStore;
        this.streamLock = builder.lock;
        this.pushDrainer = pushDrainer(builder, this::handOver);
        this.pollDrainer = drainer(builder, builder.pollSettings, null);
        this.afterCommit = builder.afterCommit;
    }

    /**
     * The drainer that pushes, {@code null} where this delivery does not push.
     */
    private static SsfOutboxDrainer pushDrainer(Builder builder, Consumer<SsfEventStream> noLongerPushed) {
        if (!builder.pushDrainerEnabled) {
            return null;
        }
        SsfSetPusher pusher = Objects.requireNonNullElseGet(builder.pusher, JdkSsfSetPusher::new);
        SsfPushDeliveryHandler pushDeliveryHandler = SsfPushDeliveryHandler.builder(builder.streamStore, pusher)
            .metrics(builder.metrics)
            .statusIndependentEventTypes(builder.statusIndependentEventTypes)
            .pushEndpointRefusal(builder.pushEndpointRefusal)
            .noLongerPushed(noLongerPushed)
            .secretStore(builder.secretStore)
            .observations(builder.observations)
            .receiverRegistrationStore(builder.receiverRegistrationStore)
            .build();
        return drainer(builder, builder.pushSettings, pushDeliveryHandler);
    }

    private static SsfOutboxDrainer drainer(Builder builder, SsfOutboxSettings settings,
            SsfPushDeliveryHandler handler) {
        SsfOutboxDrainer.Builder drainer = SsfOutboxDrainer.builder(settings, builder.store)
            .handler(handler)
            .lock(builder.lock)
            .listener(SsfOutboxListener.composite(builder.listener, deadLetters(builder.metrics)))
            .clock(builder.clock)
            .threads(builder.threads);
        if (builder.executor != null) {
            drainer.executor(builder.executor);
        }
        return drainer.build();
    }

    /**
     * Tells the metrics of every SET that is given up, pushed or polled.
     */
    private static SsfOutboxListener deadLetters(SsfTransmitterMetrics metrics) {
        if (metrics == SsfTransmitterMetrics.NOOP) {
            return SsfOutboxListener.NOOP;
        }
        return new SsfOutboxListener() {
            @Override
            public void onDeadLetter(SsfOutboxEntry entry, DeadLetterCause cause, String reason) {
                metrics.deadLettered(entry.issuer(), entry.container(),
                        SsfOutboxKinds.PUSH.equals(entry.kind()) ? "push" : "poll",
                        cause.name().toLowerCase(Locale.ROOT));
            }
        };
    }

    /**
     * @param streamStore where the streams are kept: a SET is pushed to where its stream
     * points when it is pushed, not when it was queued
     */
    public static Builder builder(SsfStreamStore streamStore) {
        SsfAssert.notNull(streamStore, "streamStore must not be null");
        return new Builder(streamStore);
    }

    /**
     * Starts the ticks that try failed pushes again and keep the outbox tidy. Without
     * them a SET is pushed when it is queued and tried again when the next one is.
     */
    public void start() {
        if (this.pushDrainer != null) {
            this.pushDrainer.start();
        }
        this.pollDrainer.start();
    }

    public SsfOutboxStore store() {
        return this.store;
    }

    /**
     * @return the drainer that pushes, {@code null} if nothing is pushed from here
     */
    public SsfOutboxDrainer pushDrainer() {
        return this.pushDrainer;
    }

    /**
     * @return the drainer that keeps the polled entries tidy
     */
    public SsfOutboxDrainer pollDrainer() {
        return this.pollDrainer;
    }

    /**
     * @return who owns the entries of a stream: the stream itself, for the kind that is
     * its delivery method
     */
    public static SsfOutboxOwner ownerOf(SsfEventStream stream) {
        return new SsfOutboxOwner(stream.isPush() ? SsfOutboxKinds.PUSH : SsfOutboxKinds.POLL, stream.issuer(),
                stream.streamId());
    }

    @Override
    public boolean deliver(SsfEventStream stream, String jti, String eventType, String encodedSet) {
        return deliver(stream, jti, eventType, encodedSet, null);
    }

    /**
     * A SET with a delay is due when the delay has passed, as an entry is that waits for
     * its next attempt: the drainer is woken then, and finds it with its next tick if
     * this node is gone by then. A receiver that polls gets it at once.
     */
    @Override
    public boolean deliver(SsfEventStream stream, String jti, String eventType, String encodedSet, Duration delay) {
        SsfAssert.notNull(stream, "stream must not be null");
        boolean due = isDue(stream, eventType);
        Duration wait = (stream.isPush() && delay != null && delay.isPositive()) ? delay : Duration.ZERO;

        SsfOutboxEntry.Builder entry = SsfOutboxEntry.builder(ownerOf(stream), jti, eventType, encodedSet)
            .container(stream.receiver())
            .status(due ? SsfOutboxStatus.PENDING : SsfOutboxStatus.HELD)
            .nextAttemptAt(wait.isPositive() ? this.clock.instant().plus(wait) : null);

        // a tracer hands over what it wants kept with the SET, to link its push to this
        // moment, and hears whether the SET was queued or the stream had it already
        var set = new SsfTransmitterObservations.QueuedSet(stream.issuer(), stream.receiver(), stream.streamId(), jti,
                eventType);
        boolean queued = this.observations.queued(set, carried -> {
            var deliveryEntry = entry.metadata(SsfOutboxSetMetadata.of(carried, stream.metadata().generation()))
                .build();
            return this.store.enqueueIfAbsent(deliveryEntry).isPresent();
        });

        if (queued && due && stream.isPush()) {
            wake(wait);
        }
        return queued;
    }

    /**
     * Whether a SET goes out now: the event that tells of a status does whatever the
     * status is (SSF 1.0, section 8.1.5), and a verification event unless the transmitter
     * holds it back; anything else waits for a paused stream to be enabled.
     */
    private boolean isDue(SsfEventStream stream, String eventType) {
        return stream.isEnabled() || this.statusIndependentEventTypes.apply(stream).contains(eventType);
    }

    @Override
    public boolean hasTaken(SsfEventStream stream, String jti) {
        SsfAssert.notNull(stream, "stream must not be null");
        return this.store.find(ownerOf(stream), jti).isPresent();
    }

    /**
     * Has the outbox looked through for what is pushed, now and not with the next tick.
     */
    @Override
    public void wake() {
        wake(Duration.ZERO);
    }

    @Override
    public void streamChanged(SsfEventStream stream) {
        streamChanged(stream, false);
    }

    /**
     * @param held whether the entries a tick holds go the way of the stream as well: for
     * the tick that found one of its own to be of a stream that is not pushed to any
     * more. For a change of the stream they stay, as a push may be under way for them
     */
    private void streamChanged(SsfEventStream stream, boolean held) {
        SsfAssert.notNull(stream, "stream must not be null");
        SsfOutboxOwner owner = ownerOf(stream);
        // what waited under the other delivery method goes the way of the stream
        SsfOutboxOwner other = owner.withKind(stream.isPush() ? SsfOutboxKinds.POLL : SsfOutboxKinds.PUSH);
        if (held) {
            this.store.handOver(other, owner.kind());
        }
        else {
            this.store.changeKind(other, owner.kind());
        }
        if (stream.isDisabled()) {
            // a disabled stream keeps nothing (SSF 1.0, section 8.1.2), but for what
            // tells its receiver that it is disabled: this is called for every change of
            // the stream, and that event may not have been fetched yet
            this.store.discardQueued(owner, this.statusIndependentEventTypes.apply(stream));
        }
        else if (stream.isEnabled()) {
            this.store.release(owner);
            if (stream.isPush()) {
                wake(Duration.ZERO);
            }
        }
        else {
            // the same for a paused stream: the event that says so stays due
            this.store.hold(owner, this.statusIndependentEventTypes.apply(stream));
        }
    }

    /**
     * The drainer found a SET that waits to be pushed for a stream that is polled by now:
     * the stream was changed while the SET was queued in a transaction that had not
     * committed, so that the change did not see it. What waits for the stream is put
     * right as for any change of it, under the lock streams are changed under and for the
     * stream as it is then; the entry the drainer holds goes with the others. If the lock
     * is not to be had, somebody is changing a stream: the drainer puts the SET off and
     * comes here again.
     */
    private void handOver(SsfEventStream seen) {
        String name = SsfTransmitterLock.streamsOf(seen.issuer());
        String holder = UUID.randomUUID().toString();
        if (!this.streamLock.tryAcquire(name, holder, STREAM_LOCK_LEASE)) {
            return;
        }
        try {
            Optional<SsfEventStream> current = this.streamStore.find(seen.issuer(), seen.streamId());
            if (current.isPresent()) {
                streamChanged(current.get(), true);
            }
            else {
                streamDeleted(seen);
            }
        }
        finally {
            this.streamLock.release(name, holder);
        }
    }

    @Override
    public void streamDeleted(SsfEventStream stream) {
        SsfAssert.notNull(stream, "stream must not be null");
        SsfOutboxOwner owner = ownerOf(stream);
        this.store.discardQueued(owner.withKind(SsfOutboxKinds.PUSH));
        this.store.discardQueued(owner.withKind(SsfOutboxKinds.POLL));
    }

    /**
     * Has what was just queued pushed: at once, or when the transaction it was queued in
     * has committed, as the entry is not there for the drainer before.
     * @param delay how long after that, zero for at once
     */
    private void wake(Duration delay) {
        if (this.pushDrainer == null) {
            return;
        }
        if (delay.isZero()) {
            this.afterCommit.execute(this.pushDrainer::wake);
            return;
        }
        // the timer of the JDK, which holds no thread while it waits; a moment more
        // than the delay, so that the entry is due when the drainer looks
        Executor later = CompletableFuture.delayedExecutor(delay.toMillis() + 50, TimeUnit.MILLISECONDS);
        this.afterCommit.execute(() -> later.execute(this.pushDrainer::wake));
    }

    @Override
    public void close() {
        if (this.pushDrainer != null) {
            this.pushDrainer.close();
        }
        this.pollDrainer.close();
    }

    /**
     * Builds an {@link SsfOutboxSetDelivery}. What it is not given keeps the outbox in
     * memory and pushes with the HTTP client of the JDK.
     */
    public static final class Builder {

        private final SsfStreamStore streamStore;

        private SsfOutboxStore store;

        private SsfSetPusher pusher;

        private Executor executor;

        private SsfTransmitterThreads threads = SsfTransmitterThreads.DEFAULTS;

        private InstantSource clock = InstantSource.system();

        private SsfTransmitterLock lock = SsfTransmitterLock.local();

        private SsfOutboxListener listener = SsfOutboxListener.NOOP;

        private Executor afterCommit = Runnable::run;

        private SsfTransmitterMetrics metrics = SsfTransmitterMetrics.NOOP;

        private SsfOutboxSettings pushSettings = SsfOutboxSettings.builder(SsfOutboxKinds.PUSH).build();

        // a receiver that fetches may be away for longer than one that is pushed to is
        // tried, and nothing happens between two polls: a week, and a tick a minute
        private SsfOutboxSettings pollSettings = SsfOutboxSettings.builder(SsfOutboxKinds.POLL)
            .pendingMaxAge(Duration.ofDays(7))
            .deadLetterRetention(Duration.ofDays(14))
            .interval(Duration.ofMinutes(1))
            .build();

        private boolean pushDrainerEnabled = true;

        private Function<SsfEventStream, Set<String>> statusIndependentEventTypes = (stream) -> SsfTransmitterSettings
            .statusIndependentEventTypes(false);

        private Function<SsfEventStream, Optional<String>> pushEndpointRefusal = (stream) -> Optional.empty();

        private SsfSecretStore secretStore = SsfSecretStore.plain();

        private SsfTransmitterObservations observations = SsfTransmitterObservations.NOOP;

        private SsfReceiverRegistrationStore receiverRegistrationStore = new InMemorySsfReceiverRegistrationStore();

        private boolean started = true;

        private Builder(SsfStreamStore streamStore) {
            this.streamStore = streamStore;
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
         * @param receiverRegistrationStore what is known of the receivers, which the
         * pusher is told with every push; by default nothing is known
         */
        public Builder receiverRegistrationStore(SsfReceiverRegistrationStore receiverRegistrationStore) {
            SsfAssert.notNull(receiverRegistrationStore, "receiverRegistrationStore must not be null");
            this.receiverRegistrationStore = receiverRegistrationStore;
            return this;
        }

        /**
         * @param observations is told of the SETs that are queued and of their pushes,
         * for a tracer; nothing by default
         */
        public Builder observations(SsfTransmitterObservations observations) {
            SsfAssert.notNull(observations, "observations must not be null");
            this.observations = observations;
            return this;
        }

        /**
         * @param secretStore where the header a receiver wants on its pushes is kept,
         * asked right before every push; {@link SsfSecretStore#plain()} by default
         */
        public Builder secretStore(SsfSecretStore secretStore) {
            SsfAssert.notNull(secretStore, "secretStore must not be null");
            this.secretStore = secretStore;
            return this;
        }

        /**
         * @param pushEndpointRefusal why the transmitter does not push to the endpoint of
         * a stream, empty if it does: asked right before every push, see
         * {@link SsfPushDeliveryHandler}. By default every endpoint is pushed to
         */
        public Builder pushEndpointRefusal(Function<SsfEventStream, Optional<String>> pushEndpointRefusal) {
            SsfAssert.notNull(pushEndpointRefusal, "pushEndpointRefusal must not be null");
            this.pushEndpointRefusal = pushEndpointRefusal;
            return this;
        }

        /**
         * @param store the outbox, in memory by default
         */
        public Builder store(SsfOutboxStore store) {
            SsfAssert.notNull(store, "store must not be null");
            this.store = store;
            return this;
        }

        /**
         * @param pusher what pushes SETs to receivers. The default trusts the certificate
         * authorities of the JDK
         */
        public Builder pusher(SsfSetPusher pusher) {
            SsfAssert.notNull(pusher, "pusher must not be null");
            this.pusher = pusher;
            return this;
        }

        /**
         * @param executor what the pushes run on when a SET was queued, a virtual thread
         * each by default. An executor that is given is not closed with the delivery
         */
        public Builder executor(Executor executor) {
            SsfAssert.notNull(executor, "executor must not be null");
            this.executor = executor;
            return this;
        }

        /**
         * @param threads where the threads of the drainers come from, virtual threads by
         * default
         */
        public Builder threads(SsfTransmitterThreads threads) {
            SsfAssert.notNull(threads, "threads must not be null");
            this.threads = threads;
            return this;
        }

        /**
         * @param clock tells the time, for a test that lets it pass. An outbox that is
         * given has a clock of its own
         */
        public Builder clock(InstantSource clock) {
            SsfAssert.notNull(clock, "clock must not be null");
            this.clock = clock;
            return this;
        }

        /**
         * @param lock keeps the drainers of several nodes apart; needed as soon as the
         * outbox is one they share
         */
        public Builder lock(SsfTransmitterLock lock) {
            SsfAssert.notNull(lock, "lock must not be null");
            this.lock = lock;
            return this;
        }

        public Builder listener(SsfOutboxListener listener) {
            SsfAssert.notNull(listener, "listener must not be null");
            this.listener = listener;
            return this;
        }

        /**
         * @param afterCommit runs a task when the transaction of the calling thread has
         * committed, and at once if there is none; nothing if it is rolled back. With an
         * outbox that queues in the transaction of the application, a SET is pushed right
         * after the commit through it rather than with the next tick. By default a task
         * runs at once, which is right for an outbox without transactions
         */
        public Builder afterCommit(Executor afterCommit) {
            SsfAssert.notNull(afterCommit, "afterCommit must not be null");
            this.afterCommit = afterCommit;
            return this;
        }

        /**
         * @param metrics is told of every push and of every SET that is given up
         */
        public Builder metrics(SsfTransmitterMetrics metrics) {
            SsfAssert.notNull(metrics, "metrics must not be null");
            this.metrics = metrics;
            return this;
        }

        /**
         * @param pushSettings how pushed SETs are drained: attempts, backoff, retention.
         * Its issuer says whose entries this drains; without one, those of every issuer
         * in the outbox, which the stream store has to know then
         */
        public Builder pushSettings(SsfOutboxSettings pushSettings) {
            SsfAssert.isTrue(pushSettings != null && SsfOutboxKinds.PUSH.equals(pushSettings.kind()),
                    "pushSettings have to be for the kind " + SsfOutboxKinds.PUSH);
            this.pushSettings = pushSettings;
            return this;
        }

        /**
         * @param pollSettings how long SETs wait to be fetched and how long they are kept
         */
        public Builder pollSettings(SsfOutboxSettings pollSettings) {
            SsfAssert.isTrue(pollSettings != null && SsfOutboxKinds.POLL.equals(pollSettings.kind()),
                    "pollSettings have to be for the kind " + SsfOutboxKinds.POLL);
            this.pollSettings = pollSettings;
            return this;
        }

        /**
         * Limits both drainers to the entries of one issuer: for a transmitter that
         * shares the outbox with others and has streams of its own.
         */
        public Builder issuer(String issuer) {
            this.pushSettings = this.pushSettings.toBuilder().issuer(issuer).build();
            this.pollSettings = this.pollSettings.toBuilder().issuer(issuer).build();
            return this;
        }

        /**
         * @param pushDrainerEnabled {@code false} to write pushed SETs into the outbox
         * and leave carrying them on to something else
         */
        public Builder pushDrainerEnabled(boolean pushDrainerEnabled) {
            this.pushDrainerEnabled = pushDrainerEnabled;
            return this;
        }

        /**
         * @param started {@code false} to build the delivery without its periodic ticks;
         * {@link SsfOutboxSetDelivery#start()} adds them
         */
        public Builder started(boolean started) {
            this.started = started;
            return this;
        }

        public SsfOutboxSetDelivery build() {
            if (this.store == null) {
                this.store = new InMemorySsfOutboxStore(this.clock);
            }
            SsfOutboxSetDelivery delivery = new SsfOutboxSetDelivery(this);
            if (this.started) {
                delivery.start();
            }
            return delivery;
        }

    }

}
