package org.easyssf.transmitter.outbox;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.outbox.SsfOutboxListener.DeadLetterCause;
import org.easyssf.transmitter.thread.SsfTransmitterThreads;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Drains the entries of one kind from an {@link SsfOutboxStore outbox}: claims what is
 * due, has the {@link SsfOutboxDeliveryHandler handler} of the kind deliver it, and
 * records what became of each entry.
 *
 * <p>
 * One tick:
 * <ol>
 * <li><b>Claim.</b> Up to {@link SsfOutboxSettings#batchSize()} due entries get the token
 * of the tick and are its for {@link SsfOutboxSettings#claimLease()}. Nothing stays
 * locked after that. The {@link SsfTransmitterLock lock} is held around the tick so that
 * two drainers do not claim at the same instant.</li>
 * <li><b>Deliver.</b> For every entry the handler prepares the delivery and the delivery
 * runs. The entries of one owner are delivered one after another, in the order they were
 * queued; with {@link SsfOutboxSettings#deliveryConcurrency()} above one, different
 * owners at the same time. After an entry of an owner failed or was put off, the rest of
 * what the tick holds for that owner is handed back: a destination that is down is tried
 * once per tick, not once per entry.</li>
 * <li><b>Record.</b> The result is stored if the entry still carries the token of the
 * tick. If the lease ran out and another tick took the entry, or the entry was held,
 * discarded or requeued meanwhile, the result is dropped.</li>
 * <li><b>Budget.</b> Once {@link SsfOutboxSettings#tickBudget()} is used up the entries
 * the tick did not get to are handed back. The first entry is delivered whatever the
 * budget, so that every tick gets somewhere.</li>
 * <li><b>Housekeeping.</b> Entries that waited longer than
 * {@link SsfOutboxSettings#pendingMaxAge()} are given up, and settled entries past their
 * retention are removed.</li>
 * </ol>
 *
 * <p>
 * A node that dies in a tick leaves entries with a token and a lease; when the lease has
 * run out they are due again. Delivery is at least once.
 *
 * <p>
 * With {@link SsfOutboxSettings#parallel()} the drainers of several nodes work at the
 * same time and take no lock. A tick then goes in rounds: it claims the oldest due entry
 * of each owner that has nothing under way, delivers these, and claims again, until
 * nothing is left, the batch size is reached or the budget is used up. An owner is with
 * one drainer at a time because only its oldest entry can be claimed and nothing of it
 * while that is under way. One case escapes this: when an entry that was put off becomes
 * due while another entry of its owner is being claimed elsewhere, two drainers may
 * deliver to that owner at once, for that one entry.
 *
 * <p>
 * A drainer without a handler only does the housekeeping: for entries a receiver fetches
 * (RFC 8936), which nobody pushes.
 *
 * <p>
 * {@link #tick()} runs one tick on the calling thread. {@link #wake()} asks for one on
 * the executor, soon, for an entry that was just queued. {@link #start()} adds a tick
 * every {@link SsfOutboxSettings#interval()}, for the entries that are tried again.
 */
public class SsfOutboxDrainer implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(SsfOutboxDrainer.class);

    /**
     * more owners than this that fail in one tick end the tick: a claim names them all
     */
    private static final int MAX_EXCLUDED_OWNERS = 500;

    private final SsfOutboxSettings settings;

    private final SsfOutboxStore store;

    private final SsfOutboxDeliveryHandler handler;

    private final SsfTransmitterLock lock;

    private final SsfOutboxListener listener;

    private final InstantSource clock;

    private final SsfTransmitterThreads threads;

    private final Executor executor;

    /** whether the executor was created here and is shut down with this */
    private final boolean ownsExecutor;

    private final String lockName;

    private final String holder = UUID.randomUUID().toString();

    /**
     * one tick of this drainer at a time; a lock rather than synchronized, which pins
     * virtual threads before JDK 24
     */
    private final ReentrantLock ticking = new ReentrantLock();

    private final AtomicBoolean requested = new AtomicBoolean();

    private volatile boolean closed;

    private volatile Thread timer;

    protected SsfOutboxDrainer(Builder builder) {
        this.settings = builder.settings;
        this.store = builder.store;
        this.handler = builder.handler;
        this.lock = builder.lock;
        this.listener = builder.listener;
        this.clock = builder.clock;
        this.ownsExecutor = builder.executor == null;
        this.threads = builder.threads;
        this.executor = (builder.executor != null) ? builder.executor
                : Executors.newThreadPerTaskExecutor(this.threads.outboxTick(this.settings.kind()));
        this.lockName = "easyssf-outbox:" + this.settings.kind()
                + ((this.settings.issuer() != null) ? ":" + this.settings.issuer() : "");
        SsfAssert.isTrue(this.handler == null || this.settings.kind().equals(SsfOutboxKinds.of(this.handler.kind())),
                "the handler has to be one for the kind " + this.settings.kind());
    }

    /**
     * @param settings what is drained and how
     * @param store the outbox
     */
    public static Builder builder(SsfOutboxSettings settings, SsfOutboxStore store) {
        SsfAssert.notNull(settings, "settings must not be null");
        SsfAssert.notNull(store, "store must not be null");
        return new Builder(settings, store);
    }

    public SsfOutboxSettings settings() {
        return this.settings;
    }

    /**
     * Starts ticking every {@link SsfOutboxSettings#interval()}; does nothing for
     * settings without one, and when called again.
     */
    public void start() {
        Duration interval = this.settings.interval();
        if (interval == null || this.closed || this.timer != null) {
            return;
        }
        Thread timer = this.threads.outboxTimer(this.settings.kind()).newThread(() -> {
            while (!this.closed) {
                try {
                    Thread.sleep(interval);
                }
                catch (InterruptedException ex) {
                    return;
                }
                wake();
            }
        });
        this.timer = timer;
        timer.start();
    }

    /**
     * Asks for a tick on the executor, soon: something was queued or became due. Several
     * calls while a tick runs make one more tick.
     */
    public void wake() {
        if (this.closed) {
            return;
        }
        this.requested.set(true);
        try {
            this.executor.execute(this::runRequested);
        }
        catch (RejectedExecutionException ex) {
            logger.debug("Not draining " + this.settings.kind() + ": the drainer is closing");
        }
    }

    private void runRequested() {
        // a tick that is woken from within itself, on an executor that runs on the
        // calling thread, runs again when it is done
        if (this.ticking.isHeldByCurrentThread()) {
            return;
        }
        while (this.requested.get() && !this.closed) {
            if (!this.ticking.tryLock()) {
                // the tick that runs looks at the request when it is done
                return;
            }
            try {
                this.requested.set(false);
                runTick();
            }
            catch (RuntimeException ex) {
                logger.warn("Draining " + this.settings.kind() + " failed", ex);
            }
            finally {
                this.ticking.unlock();
            }
        }
    }

    /**
     * Runs one tick on the calling thread, after one that is running.
     * @return what it did
     */
    public SsfOutboxTickSummary tick() {
        this.ticking.lock();
        try {
            return runTick();
        }
        finally {
            this.ticking.unlock();
        }
    }

    /**
     * Stops ticking. What waits stays in the outbox; a delivery that is under way ends by
     * itself.
     */
    @Override
    public void close() {
        this.closed = true;
        Thread timer = this.timer;
        if (timer != null) {
            timer.interrupt();
        }
        if (this.ownsExecutor && this.executor instanceof ExecutorService own) {
            own.shutdown();
        }
    }

    private SsfOutboxTickSummary runTick() {
        String kind = this.settings.kind();
        boolean locked = !this.settings.parallel();
        if (this.closed || (locked && !this.lock.tryAcquire(this.lockName, this.holder, this.settings.claimLease()))) {
            return SsfOutboxTickSummary.skipped(kind);
        }
        try {
            Instant started = this.clock.instant();
            tell((listener) -> listener.onTickStart(kind));
            Counters counters = new Counters();
            if (this.handler != null) {
                if (this.settings.parallel()) {
                    deliverInRounds(counters);
                }
                else {
                    deliver(counters);
                }
            }
            int expired = expire();
            int purged = purge();
            SsfOutboxTickSummary summary = new SsfOutboxTickSummary(kind, true, counters.claimed.get(),
                    counters.delivered.get(), counters.retried.get(), counters.deferred.get(),
                    counters.deadLettered.get(), counters.released.get(), expired, purged,
                    Duration.between(started, this.clock.instant()));
            tell((listener) -> listener.onTickEnd(summary));
            return summary;
        }
        finally {
            if (locked) {
                this.lock.release(this.lockName, this.holder);
            }
        }
    }

    /**
     * The tick of a drainer that works next to others: round after round, the oldest due
     * entry of each owner.
     */
    private void deliverInRounds(Counters counters) {
        String token = UUID.randomUUID().toString();
        Instant deadline = (this.settings.tickBudget() != null) ? this.clock.instant().plus(this.settings.tickBudget())
                : null;
        AtomicBoolean first = new AtomicBoolean(true);
        // the owners a delivery failed for or was put off: once per tick is enough
        Set<SsfOutboxOwner> tried = ConcurrentHashMap.newKeySet();
        int remaining = this.settings.batchSize();
        while (remaining > 0 && !this.closed && tried.size() < MAX_EXCLUDED_OWNERS
                && (first.get() || deadline == null || this.clock.instant().isBefore(deadline))) {
            List<SsfOutboxEntry> heads = this.store.claimDue(SsfOutboxClaim.heads(this.settings.kind(),
                    this.settings.issuer(), token, this.settings.claimLease(), remaining, tried));
            if (heads.isEmpty()) {
                return;
            }
            counters.claimed.addAndGet(heads.size());
            remaining -= heads.size();
            inParallel(heads.stream().map(List::of).toList(), (entries) -> {
                if (deliver(entries, token, deadline, first, counters)) {
                    tried.add(entries.getFirst().ownedBy());
                }
            });
        }
    }

    private void deliver(Counters counters) {
        String token = UUID.randomUUID().toString();
        List<SsfOutboxEntry> claimed = this.store
            .claimDue(new SsfOutboxClaim(this.settings.kind(), this.settings.issuer(), token,
                    this.settings.claimLease(), this.settings.batchSize(), this.settings.perOwnerBatchSize()));
        counters.claimed.set(claimed.size());
        if (claimed.isEmpty()) {
            return;
        }
        Map<SsfOutboxOwner, List<SsfOutboxEntry>> owners = new LinkedHashMap<>();
        claimed.forEach((entry) -> owners.computeIfAbsent(entry.ownedBy(), (owner) -> new ArrayList<>()).add(entry));
        // the budget starts when the claim has returned
        Instant deadline = (this.settings.tickBudget() != null) ? this.clock.instant().plus(this.settings.tickBudget())
                : null;
        AtomicBoolean first = new AtomicBoolean(true);
        inParallel(List.copyOf(owners.values()), (entries) -> deliver(entries, token, deadline, first, counters));
    }

    /**
     * Delivers to several owners, to as many at the same time as the settings allow.
     */
    private void inParallel(List<List<SsfOutboxEntry>> owners, Consumer<List<SsfOutboxEntry>> delivery) {
        int workers = Math.min(this.settings.deliveryConcurrency(), owners.size());
        if (workers <= 1) {
            owners.forEach(delivery);
            return;
        }
        Semaphore permits = new Semaphore(workers);
        try (ExecutorService delivering = Executors
            .newThreadPerTaskExecutor(this.threads.outboxDelivery(this.settings.kind()))) {
            for (List<SsfOutboxEntry> entries : owners) {
                delivering.execute(() -> {
                    permits.acquireUninterruptibly();
                    try {
                        delivery.accept(entries);
                    }
                    catch (RuntimeException ex) {
                        logger.warn("Draining " + this.settings.kind() + " failed for an owner", ex);
                    }
                    finally {
                        permits.release();
                    }
                });
            }
        }
        // leaving the block waits for every delivery, so that the tick does not give
        // its lock back while one is under way
    }

    /**
     * Delivers what the tick holds for one owner, in order.
     * @return whether a delivery failed or was put off, after which the owner is left
     * alone for the rest of the tick
     */
    private boolean deliver(List<SsfOutboxEntry> entries, String token, Instant deadline, AtomicBoolean first,
            Counters counters) {
        List<String> untouched = new ArrayList<>();
        boolean stopped = false;
        for (SsfOutboxEntry entry : entries) {
            boolean isFirst = first.compareAndSet(true, false);
            if (stopped || (!isFirst && deadline != null && !this.clock.instant().isBefore(deadline))) {
                untouched.add(entry.id());
                continue;
            }
            // read anew: the entry may have been held, discarded or taken meanwhile
            SsfOutboxEntry current = this.store.findClaimed(entry.id(), token).orElse(null);
            if (current == null) {
                continue;
            }
            SsfOutboxResult result = execute(current);
            stopped = !record(current, token, result, counters);
        }
        if (!untouched.isEmpty()) {
            counters.released.addAndGet(this.store.releaseClaims(untouched, token));
        }
        return stopped;
    }

    private SsfOutboxResult execute(SsfOutboxEntry entry) {
        try {
            SsfOutboxDelivery delivery = this.handler.prepare(entry);
            if (delivery == null) {
                return SsfOutboxResult.retry("the handler prepared no delivery");
            }
            SsfOutboxResult result = delivery.execute();
            return (result != null) ? result : SsfOutboxResult.retry("the delivery had no result");
        }
        catch (RuntimeException ex) {
            // by its type, whatever the type, in the log and with the entry: the message
            // of a handler or of what it calls is text of somebody else, and may name
            // where it delivers to. A handler says what went wrong with its result
            logger.warn("Delivering entry " + entry.id() + " (" + entry.kind() + ", " + entry.correlationId()
                    + ") failed with " + ex.getClass().getName());
            return SsfOutboxResult.retry(ex.getClass().getName());
        }
    }

    /**
     * @return whether the next entry of the same owner is worth trying in this tick
     */
    private boolean record(SsfOutboxEntry entry, String token, SsfOutboxResult result, Counters counters) {
        String id = entry.id();
        String message = result.message();
        Instant now = this.clock.instant();
        switch (result.outcome()) {
            case DELIVERED -> {
                this.store.markDelivered(id, token).ifPresent((delivered) -> {
                    counters.delivered.incrementAndGet();
                    logger.debug("Delivered entry " + id + " (" + entry.kind() + ", " + entry.correlationId() + ")");
                    tell((listener) -> listener.onDelivered(delivered));
                });
                return true;
            }
            case RETRY -> {
                int attempts = entry.attempts() + 1;
                if (this.settings.backoff().isExhausted(attempts)) {
                    deadLetter(entry, token, message, true, DeadLetterCause.ATTEMPTS_EXHAUSTED, counters);
                    return false;
                }
                Instant nextAttemptAt = now.plus(this.settings.backoff().delayAfter(attempts));
                this.store.recordFailure(id, token, nextAttemptAt, message).ifPresent((failed) -> {
                    counters.retried.incrementAndGet();
                    logger.debug("Entry " + id + " (" + entry.kind() + ", " + entry.correlationId() + ") failed the "
                            + attempts + ". time and is tried again at " + nextAttemptAt + ": " + message);
                    tell((listener) -> listener.onRetryScheduled(failed, nextAttemptAt, message));
                });
                return false;
            }
            case DEFER -> {
                Instant notBefore = (result.notBefore() != null) ? result.notBefore()
                        : now.plus((result.delay() != null) ? result.delay() : Duration.ZERO);
                this.store.defer(id, token, notBefore, message).ifPresent((deferred) -> {
                    counters.deferred.incrementAndGet();
                    logger.debug("Entry " + id + " (" + entry.kind() + ", " + entry.correlationId()
                            + ") is put off until " + notBefore + ": " + message);
                    tell((listener) -> listener.onDeferred(deferred, notBefore, message));
                });
                return false;
            }
            case DEAD_LETTER -> {
                deadLetter(entry, token, message, true, DeadLetterCause.HANDLER, counters);
                return true;
            }
            default -> {
                deadLetter(entry, token, message, false, DeadLetterCause.ORPHANED, counters);
                return true;
            }
        }
    }

    private void deadLetter(SsfOutboxEntry entry, String token, String message, boolean attempted,
            DeadLetterCause cause, Counters counters) {
        this.store.markDeadLetter(entry.id(), token, message, attempted, cause).ifPresent((dead) -> {
            counters.deadLettered.incrementAndGet();
            told(dead, cause, message);
        });
    }

    private void told(SsfOutboxEntry dead, DeadLetterCause cause, String message) {
        // what a destination answered may be in the message: not above DEBUG
        logger.warn("Gave up entry " + dead.id() + " (" + dead.kind() + ", " + dead.correlationId() + ") of "
                + dead.owner() + ": " + cause);
        logger.debug("Entry " + dead.id() + " was given up: " + message);
        tell((listener) -> listener.onDeadLetter(dead, cause, message));
    }

    private int expire() {
        Duration maxAge = this.settings.pendingMaxAge();
        if (maxAge == null) {
            return 0;
        }
        String reason = "waited longer than " + maxAge;
        List<SsfOutboxEntry> expired = this.store.expireQueued(this.settings.kind(), this.settings.issuer(),
                this.clock.instant().minus(maxAge), this.settings.batchSize(), reason);
        expired.forEach((dead) -> told(dead, DeadLetterCause.PENDING_MAX_AGE, reason));
        return expired.size();
    }

    private int purge() {
        int purged = 0;
        Instant now = this.clock.instant();
        if (this.settings.deliveredRetention() != null) {
            purged += this.store.purge(this.settings.kind(), this.settings.issuer(), SsfOutboxStatus.DELIVERED,
                    now.minus(this.settings.deliveredRetention()));
        }
        if (this.settings.deadLetterRetention() != null) {
            purged += this.store.purge(this.settings.kind(), this.settings.issuer(), SsfOutboxStatus.DEAD_LETTER,
                    now.minus(this.settings.deadLetterRetention()));
        }
        return purged;
    }

    private void tell(Consumer<SsfOutboxListener> call) {
        try {
            call.accept(this.listener);
        }
        catch (RuntimeException ex) {
            logger.warn("A listener of the outbox failed", ex);
        }
    }

    private static final class Counters {

        private final AtomicInteger claimed = new AtomicInteger();

        private final AtomicInteger delivered = new AtomicInteger();

        private final AtomicInteger retried = new AtomicInteger();

        private final AtomicInteger deferred = new AtomicInteger();

        private final AtomicInteger deadLettered = new AtomicInteger();

        private final AtomicInteger released = new AtomicInteger();

    }

    /**
     * Builds an {@link SsfOutboxDrainer}.
     */
    public static final class Builder {

        private final SsfOutboxSettings settings;

        private final SsfOutboxStore store;

        private SsfOutboxDeliveryHandler handler;

        private SsfTransmitterLock lock = SsfTransmitterLock.local();

        private SsfOutboxListener listener = SsfOutboxListener.NOOP;

        private InstantSource clock = InstantSource.system();

        private Executor executor;

        private SsfTransmitterThreads threads = SsfTransmitterThreads.DEFAULTS;

        private Builder(SsfOutboxSettings settings, SsfOutboxStore store) {
            this.settings = settings;
            this.store = store;
        }

        /**
         * @param handler delivers the entries; without one the drainer only gives up old
         * entries and removes settled ones
         */
        public Builder handler(SsfOutboxDeliveryHandler handler) {
            this.handler = handler;
            return this;
        }

        /**
         * @param lock keeps other drainers of the same entries from claiming at the same
         * instant. The default knows the drainers of this process only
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
         * @param clock tells the time, for a test that lets it pass
         */
        public Builder clock(InstantSource clock) {
            SsfAssert.notNull(clock, "clock must not be null");
            this.clock = clock;
            return this;
        }

        /**
         * @param executor what the ticks that are asked for with
         * {@link SsfOutboxDrainer#wake()} run on, a virtual thread each by default. An
         * executor that is given is not closed with the drainer
         */
        public Builder executor(Executor executor) {
            SsfAssert.notNull(executor, "executor must not be null");
            this.executor = executor;
            return this;
        }

        /**
         * @param threads where the threads of the drainer come from: its timer, its ticks
         * unless an executor is given, and its deliveries to several owners at the same
         * time. Virtual threads by default
         */
        public Builder threads(SsfTransmitterThreads threads) {
            SsfAssert.notNull(threads, "threads must not be null");
            this.threads = threads;
            return this;
        }

        public SsfOutboxDrainer build() {
            return new SsfOutboxDrainer(this);
        }

    }

}
