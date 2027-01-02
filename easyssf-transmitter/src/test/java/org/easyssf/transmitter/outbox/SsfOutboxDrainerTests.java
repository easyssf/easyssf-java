package org.easyssf.transmitter.outbox;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.easyssf.transmitter.contract.TestClock;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.outbox.SsfOutboxListener.DeadLetterCause;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The drainer against an outbox in memory and a handler that delivers nowhere. Ticks run
 * on the calling thread and time passes when a test says so.
 */
class SsfOutboxDrainerTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final SsfOutboxOwner ALICE = new SsfOutboxOwner(SsfOutboxKinds.PUSH, ISSUER, "alice");

    private static final SsfOutboxOwner BOB = new SsfOutboxOwner(SsfOutboxKinds.PUSH, ISSUER, "bob");

    private final TestClock clock = new TestClock();

    private final InMemorySsfOutboxStore store = new InMemorySsfOutboxStore(this.clock);

    /** what the handler was asked to deliver, by correlation identifier */
    private final List<String> attempted = new CopyOnWriteArrayList<>();

    private final Map<String, SsfOutboxResult> results = new ConcurrentHashMap<>();

    private volatile Function<SsfOutboxEntry, SsfOutboxResult> delivery = (entry) -> this.results
        .getOrDefault(entry.correlationId(), SsfOutboxResult.delivered());

    private final List<String> told = new CopyOnWriteArrayList<>();

    private final SsfOutboxDeliveryHandler handler = new SsfOutboxDeliveryHandler() {
        @Override
        public String kind() {
            return SsfOutboxKinds.PUSH;
        }

        @Override
        public SsfOutboxDelivery prepare(SsfOutboxEntry entry) {
            return () -> {
                SsfOutboxDrainerTests.this.attempted.add(entry.correlationId());
                return SsfOutboxDrainerTests.this.delivery.apply(entry);
            };
        }
    };

    private final SsfOutboxListener listener = new SsfOutboxListener() {
        @Override
        public void onDelivered(SsfOutboxEntry entry) {
            SsfOutboxDrainerTests.this.told.add("delivered " + entry.correlationId());
        }

        @Override
        public void onRetryScheduled(SsfOutboxEntry entry, Instant nextAttemptAt, String reason) {
            SsfOutboxDrainerTests.this.told.add("retry " + entry.correlationId() + " " + entry.attempts());
        }

        @Override
        public void onDeferred(SsfOutboxEntry entry, Instant notBefore, String reason) {
            SsfOutboxDrainerTests.this.told.add("deferred " + entry.correlationId());
        }

        @Override
        public void onDeadLetter(SsfOutboxEntry entry, DeadLetterCause cause, String reason) {
            SsfOutboxDrainerTests.this.told.add("dead " + entry.correlationId() + " " + cause);
        }
    };

    private SsfOutboxSettings.Builder settings() {
        return SsfOutboxSettings.builder(SsfOutboxKinds.PUSH)
            .interval(null)
            .backoff(new SsfOutboxBackoff(3, List.of(Duration.ofSeconds(10), Duration.ofSeconds(60))));
    }

    private SsfOutboxDrainer drainer(SsfOutboxSettings settings) {
        return SsfOutboxDrainer.builder(settings, this.store)
            .handler(this.handler)
            .listener(this.listener)
            .clock(this.clock)
            .executor(Runnable::run)
            .build();
    }

    private SsfOutboxEntry enqueue(SsfOutboxOwner owner, String correlationId) {
        this.clock.advance(Duration.ofMillis(10));
        return this.store
            .enqueue(SsfOutboxEntry.builder(owner, correlationId, "urn:example:event", "set-" + correlationId).build());
    }

    private SsfOutboxEntry stored(SsfOutboxEntry entry) {
        return this.store.find(entry.id()).orElseThrow();
    }

    @Test
    void dueEntriesAreDeliveredInTheOrderTheyWereQueued() {
        SsfOutboxEntry first = enqueue(ALICE, "a1");
        enqueue(ALICE, "a2");
        SsfOutboxTickSummary summary = drainer(settings().build()).tick();
        assertThat(this.attempted).containsExactly("a1", "a2");
        assertThat(summary.ran()).isTrue();
        assertThat(summary.claimed()).isEqualTo(2);
        assertThat(summary.delivered()).isEqualTo(2);
        assertThat(stored(first).status()).isEqualTo(SsfOutboxStatus.DELIVERED);
        assertThat(stored(first).attempts()).isEqualTo(1);
        assertThat(this.told).containsExactly("delivered a1", "delivered a2");
    }

    @Test
    void failedEntryIsTriedAgainAfterTheBackoffAndGivenUpAfterTheLastAttempt() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        this.results.put("a1", SsfOutboxResult.retry("HTTP 503"));
        SsfOutboxDrainer drainer = drainer(settings().build());

        assertThat(drainer.tick().retried()).isEqualTo(1);
        assertThat(stored(entry).nextAttemptAt()).isEqualTo(this.clock.instant().plusSeconds(10));
        assertThat(stored(entry).lastError()).isEqualTo("HTTP 503");
        // not before its time
        drainer.tick();
        assertThat(this.attempted).hasSize(1);

        this.clock.advance(Duration.ofSeconds(10));
        drainer.tick();
        assertThat(stored(entry).nextAttemptAt()).isEqualTo(this.clock.instant().plusSeconds(60));

        this.clock.advance(Duration.ofSeconds(60));
        assertThat(drainer.tick().deadLettered()).isEqualTo(1);
        assertThat(this.attempted).hasSize(3);
        assertThat(stored(entry).status()).isEqualTo(SsfOutboxStatus.DEAD_LETTER);
        assertThat(stored(entry).attempts()).isEqualTo(3);
        assertThat(this.told).containsExactly("retry a1 1", "retry a1 2", "dead a1 ATTEMPTS_EXHAUSTED");
    }

    @Test
    void deferredEntryCostsNoAttempt() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        this.results.put("a1", SsfOutboxResult.defer(Duration.ofSeconds(120), "Retry-After"));
        SsfOutboxDrainer drainer = drainer(settings().build());
        for (int round = 0; round < 5; round++) {
            assertThat(drainer.tick().deferred()).isEqualTo(1);
            assertThat(stored(entry).nextAttemptAt()).isEqualTo(this.clock.instant().plusSeconds(120));
            this.clock.advance(Duration.ofSeconds(120));
        }
        assertThat(stored(entry).attempts()).isZero();
        assertThat(stored(entry).status()).isEqualTo(SsfOutboxStatus.PENDING);
    }

    @Test
    void refusedAndOrphanedEntriesAreGivenUpAtOnce() {
        SsfOutboxEntry refused = enqueue(ALICE, "refused");
        SsfOutboxEntry orphaned = enqueue(ALICE, "orphaned");
        SsfOutboxEntry fine = enqueue(ALICE, "fine");
        this.results.put("refused", SsfOutboxResult.deadLetter("HTTP 400 invalid_request"));
        this.results.put("orphaned", SsfOutboxResult.orphaned("the stream is gone"));

        assertThat(drainer(settings().build()).tick().deadLettered()).isEqualTo(2);
        assertThat(stored(refused).attempts()).isEqualTo(1);
        // nothing was tried for an entry without a destination
        assertThat(stored(orphaned).attempts()).isZero();
        // neither keeps the owner's next entry waiting
        assertThat(stored(fine).status()).isEqualTo(SsfOutboxStatus.DELIVERED);
        assertThat(this.told).containsExactly("dead refused HANDLER", "dead orphaned ORPHANED", "delivered fine");
    }

    @Test
    void destinationThatFailsIsTriedOncePerTick() {
        enqueue(ALICE, "a1");
        SsfOutboxEntry second = enqueue(ALICE, "a2");
        enqueue(BOB, "b1");
        this.delivery = (entry) -> entry.owner().equals("alice") ? SsfOutboxResult.retry("down")
                : SsfOutboxResult.delivered();

        SsfOutboxTickSummary summary = drainer(settings().build()).tick();
        assertThat(this.attempted).containsExactly("a1", "b1");
        assertThat(summary.released()).isEqualTo(1);
        // handed back as it was: due, and not counted an attempt
        assertThat(stored(second).attempts()).isZero();
        assertThat(stored(second).claimToken()).isNull();
    }

    @Test
    void handlerThatThrowsCountsAsAFailedAttempt() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        this.delivery = (failing) -> {
            throw new IllegalStateException("boom");
        };
        assertThat(drainer(settings().build()).tick().retried()).isEqualTo(1);
        assertThat(stored(entry).attempts()).isEqualTo(1);
        // by its type: what an exception of somebody else says may name the endpoint
        assertThat(stored(entry).lastError()).isEqualTo("java.lang.IllegalStateException");
    }

    /**
     * A stream that is paused while its SET is under way does not take the entry from the
     * tick: the receiver has the SET, and it is not pushed again when the stream is
     * enabled.
     */
    @Test
    void resultForAnEntryWhoseStreamWasPausedMeanwhileCounts() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        SsfOutboxEntry later = enqueue(ALICE, "a2");
        this.delivery = (delivering) -> {
            // the stream is paused while its SET is under way
            assertThat(this.store.hold(ALICE)).isEqualTo(1);
            return SsfOutboxResult.delivered();
        };
        SsfOutboxTickSummary summary = drainer(settings().batchSize(1).build()).tick();
        assertThat(summary.delivered()).isEqualTo(1);
        assertThat(stored(entry).status()).isEqualTo(SsfOutboxStatus.DELIVERED);
        assertThat(stored(later).status()).isEqualTo(SsfOutboxStatus.HELD);
    }

    @Test
    void tickHandsBackWhatItDoesNotGetToWithinItsBudget() {
        enqueue(ALICE, "a1");
        enqueue(ALICE, "a2");
        enqueue(BOB, "b1");
        this.delivery = (entry) -> {
            this.clock.advance(Duration.ofSeconds(20));
            return SsfOutboxResult.delivered();
        };
        SsfOutboxDrainer drainer = drainer(settings().tickBudget(Duration.ofSeconds(30)).build());

        SsfOutboxTickSummary first = drainer.tick();
        assertThat(this.attempted).containsExactly("a1", "a2");
        assertThat(first.released()).isEqualTo(1);
        // the next tick takes it up, and delivers its first entry whatever the budget
        assertThat(drainer.tick().delivered()).isEqualTo(1);
        assertThat(this.attempted).containsExactly("a1", "a2", "b1");
    }

    @Test
    void ownersAreDeliveredToAtTheSameTimeAndEachInOrder() throws Exception {
        for (int i = 1; i <= 3; i++) {
            enqueue(ALICE, "a" + i);
            enqueue(BOB, "b" + i);
        }
        CountDownLatch bothStarted = new CountDownLatch(2);
        this.delivery = (entry) -> {
            bothStarted.countDown();
            try {
                // the first entry of each owner waits for the other owner's
                assertThat(bothStarted.await(5, TimeUnit.SECONDS)).isTrue();
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return SsfOutboxResult.delivered();
        };
        assertThat(drainer(settings().deliveryConcurrency(2).build()).tick().delivered()).isEqualTo(6);
        List<String> alice = new ArrayList<>(this.attempted);
        alice.removeIf((correlationId) -> correlationId.startsWith("b"));
        assertThat(alice).containsExactly("a1", "a2", "a3");
    }

    @Test
    void parallelDrainerDeliversAllOfAnOwnerInOrderAndWithoutTheLock() {
        enqueue(ALICE, "a1");
        enqueue(BOB, "b1");
        enqueue(ALICE, "a2");
        enqueue(ALICE, "a3");
        SsfTransmitterLock taken = new SsfTransmitterLock() {
            @Override
            public boolean tryAcquire(String name, String holder, Duration lease) {
                return false;
            }

            @Override
            public void release(String name, String holder) {
            }
        };
        SsfOutboxDrainer drainer = SsfOutboxDrainer.builder(settings().parallel(true).build(), this.store)
            .handler(this.handler)
            .lock(taken)
            .clock(this.clock)
            .build();
        SsfOutboxTickSummary summary = drainer.tick();
        assertThat(summary.ran()).isTrue();
        assertThat(summary.delivered()).isEqualTo(4);
        // round by round: the oldest entry of each owner
        assertThat(this.attempted).containsExactly("a1", "b1", "a2", "a3");
    }

    @Test
    void parallelDrainerTriesADestinationThatFailsOncePerTick() {
        enqueue(ALICE, "a1");
        SsfOutboxEntry second = enqueue(ALICE, "a2");
        enqueue(BOB, "b1");
        enqueue(BOB, "b2");
        this.delivery = (entry) -> entry.owner().equals("alice") ? SsfOutboxResult.retry("down")
                : SsfOutboxResult.delivered();
        SsfOutboxTickSummary summary = drainer(settings().parallel(true).build()).tick();
        assertThat(this.attempted).containsExactly("a1", "b1", "b2");
        assertThat(summary.retried()).isEqualTo(1);
        assertThat(stored(second).attempts()).isZero();
        assertThat(stored(second).claimToken()).isNull();
    }

    @Test
    void parallelDrainerStopsAtItsBatchSize() {
        for (int i = 1; i <= 5; i++) {
            enqueue(ALICE, "a" + i);
        }
        assertThat(drainer(settings().parallel(true).batchSize(3).build()).tick().delivered()).isEqualTo(3);
        assertThat(this.attempted).containsExactly("a1", "a2", "a3");
    }

    @Test
    void entriesThatWaitedTooLongAreGivenUpAndSettledOnesRemoved() {
        SsfOutboxEntry delivered = enqueue(ALICE, "a1");
        SsfOutboxDrainer drainer = drainer(settings().pendingMaxAge(Duration.ofDays(1))
            .deliveredRetention(Duration.ofHours(1))
            .deadLetterRetention(Duration.ofDays(2))
            .build());
        drainer.tick();
        SsfOutboxEntry held = this.store.enqueue(
                SsfOutboxEntry.builder(ALICE, "held", "urn:example:event", "set").status(SsfOutboxStatus.HELD).build());

        this.clock.advance(Duration.ofDays(1).plusSeconds(1));
        SsfOutboxTickSummary summary = drainer.tick();
        assertThat(summary.expired()).isEqualTo(1);
        assertThat(summary.purged()).isEqualTo(1);
        assertThat(this.store.find(delivered.id())).isEmpty();
        assertThat(stored(held).status()).isEqualTo(SsfOutboxStatus.DEAD_LETTER);
        assertThat(this.told).contains("dead held PENDING_MAX_AGE");

        // kept for its two days from when it was given up, not from when it was queued
        this.clock.advance(Duration.ofDays(1));
        assertThat(drainer.tick().purged()).isZero();
        this.clock.advance(Duration.ofDays(1).plusSeconds(1));
        assertThat(drainer.tick().purged()).isEqualTo(1);
        assertThat(this.store.find(held.id())).isEmpty();
    }

    @Test
    void drainerWithoutAHandlerOnlyKeepsTheOutboxTidy() {
        SsfOutboxOwner polled = ALICE.withKind(SsfOutboxKinds.POLL);
        SsfOutboxEntry entry = enqueue(polled, "a1");
        SsfOutboxDrainer drainer = SsfOutboxDrainer
            .builder(SsfOutboxSettings.builder(SsfOutboxKinds.POLL)
                .interval(null)
                .pendingMaxAge(Duration.ofDays(7))
                .deadLetterRetention(Duration.ofDays(14))
                .build(), this.store)
            .clock(this.clock)
            .build();
        assertThat(drainer.tick().claimed()).isZero();
        assertThat(stored(entry).status()).isEqualTo(SsfOutboxStatus.PENDING);
        this.clock.advance(Duration.ofDays(8));
        assertThat(drainer.tick().expired()).isEqualTo(1);
        // and it is there to be looked at, not removed by the tick that gave it up
        assertThat(stored(entry).status()).isEqualTo(SsfOutboxStatus.DEAD_LETTER);
    }

    @Test
    void deadLetterIsKeptForItsRetentionFromWhenItWasGivenUp() {
        // a retention shorter than the time an entry may wait: the entry is not removed
        // by the tick that gives it up, as it was when both counted from the queueing
        SsfOutboxEntry held = this.store.enqueue(
                SsfOutboxEntry.builder(ALICE, "held", "urn:example:event", "set").status(SsfOutboxStatus.HELD).build());
        SsfOutboxDrainer drainer = drainer(
                settings().pendingMaxAge(Duration.ofDays(14)).deadLetterRetention(Duration.ofDays(7)).build());
        this.clock.advance(Duration.ofDays(14).plusSeconds(1));
        SsfOutboxTickSummary summary = drainer.tick();
        assertThat(summary.expired()).isEqualTo(1);
        assertThat(summary.purged()).isZero();
        assertThat(stored(held).status()).isEqualTo(SsfOutboxStatus.DEAD_LETTER);

        this.clock.advance(Duration.ofDays(6));
        assertThat(drainer.tick().purged()).isZero();
        this.clock.advance(Duration.ofDays(1).plusSeconds(1));
        assertThat(drainer.tick().purged()).isEqualTo(1);
        assertThat(this.store.find(held.id())).isEmpty();
    }

    @Test
    void drainerForAnIssuerLeavesTheEntriesOfOthers() {
        SsfOutboxEntry other = enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, "https://other.example", "alice"), "o1");
        enqueue(ALICE, "a1");
        drainer(settings().issuer(ISSUER).build()).tick();
        assertThat(this.attempted).containsExactly("a1");
        assertThat(stored(other).status()).isEqualTo(SsfOutboxStatus.PENDING);
    }

    @Test
    void tickDoesNotRunWhileAnotherDrainerOfTheSameEntriesHasTheLock() {
        enqueue(ALICE, "a1");
        SsfTransmitterLock taken = new SsfTransmitterLock() {
            @Override
            public boolean tryAcquire(String name, String holder, Duration lease) {
                return false;
            }

            @Override
            public void release(String name, String holder) {
            }
        };
        SsfOutboxDrainer drainer = SsfOutboxDrainer.builder(settings().build(), this.store)
            .handler(this.handler)
            .lock(taken)
            .clock(this.clock)
            .build();
        assertThat(drainer.tick().ran()).isFalse();
        assertThat(this.attempted).isEmpty();
    }

    @Test
    void wakingRunsATickAndAClosedDrainerStaysAsleep() {
        enqueue(ALICE, "a1");
        SsfOutboxDrainer drainer = drainer(settings().build());
        drainer.wake();
        assertThat(this.attempted).containsExactly("a1");

        drainer.close();
        enqueue(ALICE, "a2");
        drainer.wake();
        assertThat(drainer.tick().ran()).isFalse();
        assertThat(this.attempted).containsExactly("a1");
    }

    @Test
    void listenerThatThrowsChangesNothing() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        SsfOutboxListener failing = new SsfOutboxListener() {
            @Override
            public void onDelivered(SsfOutboxEntry delivered) {
                throw new IllegalStateException("listener");
            }
        };
        SsfOutboxDrainer drainer = SsfOutboxDrainer.builder(settings().build(), this.store)
            .handler(this.handler)
            .listener(SsfOutboxListener.composite(failing, this.listener))
            .clock(this.clock)
            .build();
        assertThat(drainer.tick().delivered()).isEqualTo(1);
        assertThat(stored(entry).status()).isEqualTo(SsfOutboxStatus.DELIVERED);
        // the listener after the failing one is still told
        assertThat(this.told).containsExactly("delivered a1");
    }

    @Test
    void uncheckedPushFailureDoesNotCopyTheEndpointIntoTheOutbox() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        var pusher = new org.easyssf.transmitter.delivery.push.SsfHttpSetPusher((request) -> {
            throw new IllegalStateException("Cannot POST to " + request.uri());
        });
        var endpoint = java.net.URI.create("https://receiver.example/push?token=push-secret");
        this.delivery = (item) -> org.easyssf.transmitter.delivery.push.SsfPushDeliveryHandler
            .resultOf(pusher.push(endpoint, null, "set"));
        assertThat(drainer(settings().build()).tick().retried()).isEqualTo(1);
        assertThat(stored(entry).lastError()).doesNotContain("push-secret");
    }

    /**
     * A handler of the application may throw an exception of easyssf with words of its
     * own. They are not kept with the entry either.
     */
    @Test
    void handlerThatThrowsAnExceptionOfEasyssfIsNamedByItsTypeAsWell() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        this.delivery = (failing) -> {
            throw new org.easyssf.transmitter.stream.SsfTransmitterException(
                    org.easyssf.transmitter.stream.SsfTransmitterException.Reason.INVALID_REQUEST,
                    "POST https://receiver.example/push?token=push-secret failed");
        };
        assertThat(drainer(settings().build()).tick().retried()).isEqualTo(1);
        assertThat(stored(entry).lastError()).isEqualTo("org.easyssf.transmitter.stream.SsfTransmitterException");
    }

}
