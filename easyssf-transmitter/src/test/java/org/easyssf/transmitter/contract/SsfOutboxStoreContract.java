package org.easyssf.transmitter.contract;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.easyssf.transmitter.outbox.SsfOutboxClaim;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxListener.DeadLetterCause;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.outbox.SsfOutboxSettings;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * What every {@link SsfOutboxStore} has to do, whatever it keeps the entries in. A store
 * is tested by a class that extends this and makes the store.
 *
 * <p>
 * In a package of its own, which the test JAR of the module holds and nothing else: the
 * tests of a store in another module extend it from there. Its methods are public so that
 * they are tests there as well.
 */
public abstract class SsfOutboxStoreContract {

    protected static final String ISSUER = "https://transmitter.example";

    protected static final Duration LEASE = Duration.ofMinutes(5);

    protected static final SsfOutboxOwner ALICE = new SsfOutboxOwner(SsfOutboxKinds.PUSH, ISSUER, "alice");

    protected static final SsfOutboxOwner BOB = new SsfOutboxOwner(SsfOutboxKinds.PUSH, ISSUER, "bob");

    protected final TestClock clock = new TestClock();

    protected SsfOutboxStore store;

    /**
     * @param clock the clock the store has to tell the time by
     * @return an empty store
     */
    protected abstract SsfOutboxStore createStore(TestClock clock);

    @BeforeEach
    public void create() {
        this.store = createStore(this.clock);
    }

    protected SsfOutboxEntry enqueue(SsfOutboxOwner owner, String correlationId) {
        // entries are told apart by when they were queued
        this.clock.advance(Duration.ofMillis(10));
        return this.store
            .enqueue(SsfOutboxEntry.builder(owner, correlationId, "urn:example:event", "set-" + correlationId)
                .container("stream-of-" + owner.name())
                .build());
    }

    protected List<SsfOutboxEntry> claim(String token, int limit) {
        return this.store.claimDue(new SsfOutboxClaim(SsfOutboxKinds.PUSH, null, token, LEASE, limit, 0));
    }

    private static List<String> correlationIds(List<SsfOutboxEntry> entries) {
        return entries.stream().map(SsfOutboxEntry::correlationId).toList();
    }

    @Test
    public void entryIsQueuedPendingAndDue() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        assertThat(entry.id()).isNotBlank();
        assertThat(entry.status()).isEqualTo(SsfOutboxStatus.PENDING);
        assertThat(entry.attempts()).isZero();
        assertThat(entry.createdAt()).isEqualTo(this.clock.instant());
        assertThat(entry.nextAttemptAt()).isEqualTo(this.clock.instant());
        assertThat(entry.container()).isEqualTo("stream-of-alice");
        assertThat(entry.payload()).isEqualTo("set-a1");
        assertThat(this.store.find(entry.id())).contains(entry);
        assertThat(this.store.find("unknown")).isEmpty();
    }

    @Test
    public void entryIsNotQueuedTwice() {
        SsfOutboxEntry first = enqueue(ALICE, "a1");
        SsfOutboxEntry again = enqueue(ALICE, "a1");
        assertThat(again.id()).isEqualTo(first.id());
        assertThat(this.store.count(ALICE, SsfOutboxStatus.PENDING)).isEqualTo(1);

        // not even after it was delivered: that is what delivered entries are kept for
        this.store.markDelivered(claim("t1", 10).get(0).id(), "t1");
        assertThat(enqueue(ALICE, "a1").status()).isEqualTo(SsfOutboxStatus.DELIVERED);
    }

    @Test
    public void storeSaysWhetherItQueuedAnEntryOrHadIt() {
        SsfOutboxEntry entry = SsfOutboxEntry.builder(ALICE, "a1", "urn:example:event", "set-a1")
            .container("stream-of-" + ALICE.name())
            .build();
        // the second is not stored, whatever it holds
        SsfOutboxEntry other = SsfOutboxEntry.builder(ALICE, "a1", "urn:example:event", "another-set")
            .container("stream-of-" + ALICE.name())
            .build();
        SsfOutboxEntry stored = this.store.enqueueIfAbsent(entry).orElseThrow();
        assertThat(stored.id()).isNotNull();
        assertThat(this.store.enqueueIfAbsent(other)).isEmpty();
        assertThat(this.store.find(ALICE, "a1").orElseThrow().payload()).isEqualTo("set-a1");
        assertThat(this.store.enqueueIfAbsent(SsfOutboxEntry.builder(BOB, "a1", "urn:example:event", "set-a1")
            .container("stream-of-" + BOB.name())
            .build())).isPresent();
    }

    @Test
    public void entryIsFoundByItsOwnerAndCorrelationIdWhateverItsKindAndStatus() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        assertThat(this.store.find(ALICE, "a1")).contains(entry);
        // what enqueue takes for the same entry
        assertThat(this.store.find(ALICE.withKind(SsfOutboxKinds.POLL), "a1")).contains(entry);
        assertThat(this.store.find(BOB, "a1")).isEmpty();
        assertThat(this.store.find(ALICE, "a2")).isEmpty();

        claim("t1", 10);
        this.store.markDelivered(entry.id(), "t1");
        assertThat(this.store.find(ALICE, "a1").orElseThrow().status()).isEqualTo(SsfOutboxStatus.DELIVERED);
    }

    @Test
    public void sameCorrelationIdOfAnotherOwnerIsAnotherEntry() {
        SsfOutboxEntry alice = enqueue(ALICE, "same");
        assertThat(enqueue(BOB, "same").id()).isNotEqualTo(alice.id());
        assertThat(enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, "https://other.example", "alice"), "same").id())
            .isNotEqualTo(alice.id());
    }

    @Test
    public void entryThatIsNotDueIsNotClaimed() {
        this.store.enqueue(SsfOutboxEntry.builder(ALICE, "later", "urn:example:event", "set")
            .nextAttemptAt(this.clock.instant().plusSeconds(60))
            .build());
        assertThat(claim("t1", 10)).isEmpty();
        this.clock.advance(Duration.ofSeconds(60));
        assertThat(correlationIds(claim("t1", 10))).containsExactly("later");
    }

    @Test
    public void claimedEntryIsNobodyElsesUntilTheLeaseEnds() {
        enqueue(ALICE, "a1");
        List<SsfOutboxEntry> claimed = claim("t1", 10);
        assertThat(claimed).hasSize(1);
        assertThat(claimed.get(0).claimToken()).isEqualTo("t1");
        assertThat(claimed.get(0).claimedUntil()).isEqualTo(this.clock.instant().plus(LEASE));
        assertThat(claim("t2", 10)).isEmpty();

        this.clock.advance(LEASE);
        assertThat(correlationIds(claim("t2", 10))).containsExactly("a1");
    }

    @Test
    public void resultOfATickThatLostItsEntryIsDropped() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        claim("t1", 10);
        this.clock.advance(LEASE);
        claim("t2", 10);

        assertThat(this.store.findClaimed(entry.id(), "t1")).isEmpty();
        assertThat(this.store.markDelivered(entry.id(), "t1")).isEmpty();
        assertThat(this.store.recordFailure(entry.id(), "t1", this.clock.instant(), "late")).isEmpty();
        assertThat(this.store.defer(entry.id(), "t1", this.clock.instant(), "late")).isEmpty();
        assertThat(this.store.markDeadLetter(entry.id(), "t1", "late", true)).isEmpty();
        assertThat(this.store.releaseClaims(List.of(entry.id()), "t1")).isZero();
        assertThat(this.store.find(entry.id()).orElseThrow().claimToken()).isEqualTo("t2");
        assertThat(this.store.markDelivered(entry.id(), "t2")).isPresent();
    }

    @Test
    public void lateResultCountsWhileNobodyElseTookTheEntry() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        claim("t1", 10);
        this.clock.advance(LEASE.plusSeconds(1));
        assertThat(this.store.markDelivered(entry.id(), "t1")).isPresent();
    }

    @Test
    public void ownerWithAnEntryInFlightIsLeftAlone() {
        enqueue(ALICE, "a1");
        assertThat(claim("t1", 1)).hasSize(1);
        enqueue(ALICE, "a2");
        enqueue(BOB, "b1");
        // another tick: nothing of alice, whose first entry is under way
        assertThat(correlationIds(claim("t2", 10))).containsExactly("b1");
        // the same tick may take more of what is its own
        assertThat(correlationIds(claim("t1", 10))).containsExactly("a2");
    }

    @Test
    public void oldestEntriesAreClaimedFirst() {
        enqueue(ALICE, "a1");
        enqueue(BOB, "b1");
        enqueue(ALICE, "a2");
        assertThat(correlationIds(claim("t1", 2))).containsExactly("a1", "b1");
    }

    @Test
    public void claimGoesRoundTheOwnersWithALimitPerOwner() {
        enqueue(ALICE, "a1");
        enqueue(ALICE, "a2");
        enqueue(ALICE, "a3");
        enqueue(BOB, "b1");
        List<SsfOutboxEntry> claimed = this.store
            .claimDue(new SsfOutboxClaim(SsfOutboxKinds.PUSH, null, "t1", LEASE, 3, 1));
        assertThat(correlationIds(claimed)).containsExactlyInAnyOrder("a1", "b1", "a2");
        assertThat(correlationIds(claimed.stream().filter((entry) -> entry.owner().equals("alice")).toList()))
            .containsExactly("a1", "a2");
    }

    @Test
    public void claimForAnIssuerLeavesTheEntriesOfOthers() {
        enqueue(ALICE, "a1");
        enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, "https://other.example", "alice"), "o1");
        assertThat(correlationIds(
                this.store.claimDue(new SsfOutboxClaim(SsfOutboxKinds.PUSH, ISSUER, "t1", LEASE, 10, 0))))
            .containsExactly("a1");
    }

    @Test
    public void claimOfAKindLeavesTheEntriesOfOthers() {
        enqueue(ALICE.withKind(SsfOutboxKinds.POLL), "p1");
        assertThat(claim("t1", 10)).isEmpty();
    }

    protected List<SsfOutboxEntry> claimHeads(String token, int limit, SsfOutboxOwner... excluded) {
        return this.store
            .claimDue(SsfOutboxClaim.heads(SsfOutboxKinds.PUSH, null, token, LEASE, limit, Set.of(excluded)));
    }

    @Test
    public void headsOnlyClaimTakesTheOldestDueEntryOfEachOwner() {
        SsfOutboxEntry first = enqueue(ALICE, "a1");
        enqueue(ALICE, "a2");
        enqueue(BOB, "b1");
        assertThat(correlationIds(claimHeads("t1", 10))).containsExactly("a1", "b1");
        // nothing of an owner that has an entry under way, whoever asks
        assertThat(claimHeads("t2", 10)).isEmpty();
        assertThat(claimHeads("t1", 10)).isEmpty();

        this.store.markDelivered(first.id(), "t1");
        assertThat(correlationIds(claimHeads("t2", 10))).containsExactly("a2");
    }

    @Test
    public void headOfAnOwnerIsItsOldestEntryThatIsDue() {
        SsfOutboxEntry failed = enqueue(ALICE, "a1");
        enqueue(ALICE, "a2");
        claimHeads("t1", 10);
        this.store.recordFailure(failed.id(), "t1", this.clock.instant().plusSeconds(60), "down");
        // the entry that waits for its next attempt does not hold the others back
        List<SsfOutboxEntry> next = claimHeads("t2", 10);
        assertThat(correlationIds(next)).containsExactly("a2");
        this.store.markDelivered(next.get(0).id(), "t2");
        this.clock.advance(Duration.ofSeconds(60));
        assertThat(correlationIds(claimHeads("t3", 10))).containsExactly("a1");
    }

    @Test
    public void headsOnlyClaimLeavesTheOwnersItIsToldToAndKeepsToItsLimit() {
        enqueue(ALICE, "a1");
        enqueue(BOB, "b1");
        enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, ISSUER, "carol"), "c1");
        assertThat(correlationIds(claimHeads("t1", 1, ALICE))).containsExactly("b1");
        assertThat(correlationIds(claimHeads("t2", 10, ALICE))).containsExactly("c1");
        assertThat(correlationIds(claimHeads("t3", 10))).containsExactly("a1");
    }

    @Test
    public void headsOnlyClaimForAnIssuerLeavesTheEntriesOfOthers() {
        enqueue(ALICE, "a1");
        enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, "https://other.example", "alice"), "o1");
        assertThat(correlationIds(
                this.store.claimDue(SsfOutboxClaim.heads(SsfOutboxKinds.PUSH, ISSUER, "t1", LEASE, 10, Set.of()))))
            .containsExactly("a1");
    }

    /**
     * Drainers that work at the same time: every entry is delivered once, and no owner is
     * with two of them at once.
     */
    @Test
    public void manyHeadsOnlyClaimsAtOnceNeverShareAnOwnerOrAnEntry() throws Exception {
        int owners = 12;
        int entriesPerOwner = 3;
        for (int entry = 0; entry < entriesPerOwner; entry++) {
            for (int owner = 0; owner < owners; owner++) {
                enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, ISSUER, "owner-" + owner),
                        "set-" + owner + "-" + entry);
            }
        }
        Set<SsfOutboxOwner> underWay = ConcurrentHashMap.newKeySet();
        List<String> delivered = new CopyOnWriteArrayList<>();
        List<String> violations = new CopyOnWriteArrayList<>();
        int drainers = 6;
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(drainers)) {
            for (int drainer = 0; drainer < drainers; drainer++) {
                int number = drainer;
                executor.execute(() -> {
                    try {
                        start.await();
                        // a few empty rounds in a row: the others are done as well
                        for (int idle = 0, round = 0; idle < 20 && round < 2000; round++) {
                            String token = "drainer-" + number + "-" + round;
                            List<SsfOutboxEntry> heads = this.store
                                .claimDue(SsfOutboxClaim.heads(SsfOutboxKinds.PUSH, null, token, LEASE, 4, Set.of()));
                            idle = heads.isEmpty() ? idle + 1 : 0;
                            for (SsfOutboxEntry head : heads) {
                                if (!underWay.add(head.ownedBy())) {
                                    violations.add("two drainers at " + head.owner());
                                }
                            }
                            for (SsfOutboxEntry head : heads) {
                                delivered.add(head.correlationId());
                                // gone from the set before the claim ends
                                underWay.remove(head.ownedBy());
                                if (this.store.markDelivered(head.id(), token).isEmpty()) {
                                    violations.add("lost " + head.correlationId());
                                }
                            }
                            if (heads.isEmpty()) {
                                Thread.sleep(5);
                            }
                        }
                    }
                    catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    catch (RuntimeException ex) {
                        violations.add(ex.toString());
                    }
                });
            }
            start.countDown();
        }
        assertThat(violations).isEmpty();
        assertThat(delivered).hasSize(owners * entriesPerOwner).doesNotHaveDuplicates();
        assertThat(this.store.countByStatus(SsfOutboxKinds.PUSH, ISSUER))
            .containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, (long) owners * entriesPerOwner));
    }

    @Test
    public void deliveredEntryIsSettledAndCounted() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        claim("t1", 10);
        SsfOutboxEntry delivered = this.store.markDelivered(entry.id(), "t1").orElseThrow();
        assertThat(delivered.status()).isEqualTo(SsfOutboxStatus.DELIVERED);
        assertThat(delivered.attempts()).isEqualTo(1);
        assertThat(delivered.settledAt()).isEqualTo(this.clock.instant());
        assertThat(delivered.claimToken()).isNull();
        assertThat(claim("t2", 10)).isEmpty();
    }

    @Test
    public void failedEntryIsDueAgainLater() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        claim("t1", 10);
        SsfOutboxEntry failed = this.store
            .recordFailure(entry.id(), "t1", this.clock.instant().plusSeconds(30), "HTTP 503")
            .orElseThrow();
        assertThat(failed.status()).isEqualTo(SsfOutboxStatus.PENDING);
        assertThat(failed.attempts()).isEqualTo(1);
        assertThat(failed.lastError()).isEqualTo("HTTP 503");
        assertThat(failed.claimToken()).isNull();
        assertThat(claim("t2", 10)).isEmpty();
        this.clock.advance(Duration.ofSeconds(30));
        assertThat(claim("t2", 10)).hasSize(1);
    }

    @Test
    public void deferredEntryIsDueAgainLaterWithoutAnAttempt() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        claim("t1", 10);
        SsfOutboxEntry deferred = this.store
            .defer(entry.id(), "t1", this.clock.instant().plusSeconds(30), "Retry-After")
            .orElseThrow();
        assertThat(deferred.attempts()).isZero();
        assertThat(deferred.lastError()).isEqualTo("Retry-After");
        assertThat(claim("t2", 10)).isEmpty();
        this.clock.advance(Duration.ofSeconds(30));
        assertThat(claim("t2", 10)).hasSize(1);
    }

    @Test
    public void entryThatIsGivenUpIsNotClaimedAgain() {
        SsfOutboxEntry refused = enqueue(ALICE, "a1");
        SsfOutboxEntry orphaned = enqueue(ALICE, "a2");
        claim("t1", 10);
        SsfOutboxEntry dead = this.store.markDeadLetter(refused.id(), "t1", "refused", true).orElseThrow();
        assertThat(dead.status()).isEqualTo(SsfOutboxStatus.DEAD_LETTER);
        assertThat(dead.attempts()).isEqualTo(1);
        assertThat(dead.lastError()).isEqualTo("refused");
        assertThat(this.store.markDeadLetter(orphaned.id(), "t1", "gone", false).orElseThrow().attempts()).isZero();
        this.clock.advance(Duration.ofDays(1));
        assertThat(claim("t2", 10)).isEmpty();
    }

    @Test
    public void entriesHandedBackAreDueAtOnce() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        claim("t1", 10);
        assertThat(this.store.releaseClaims(List.of(entry.id(), "unknown"), "t1")).isEqualTo(1);
        assertThat(claim("t2", 10)).hasSize(1);
    }

    @Test
    public void heldEntriesWaitUntilTheyAreReleased() {
        enqueue(ALICE, "a1");
        this.store.enqueue(
                SsfOutboxEntry.builder(ALICE, "a2", "urn:example:event", "set").status(SsfOutboxStatus.HELD).build());
        enqueue(BOB, "b1");
        assertThat(this.store.hold(ALICE)).isEqualTo(1);
        assertThat(this.store.count(ALICE, SsfOutboxStatus.HELD)).isEqualTo(2);
        assertThat(correlationIds(claim("t1", 10))).containsExactly("b1");
        assertThat(this.store.findPending(ALICE, 10)).isEmpty();

        assertThat(this.store.release(ALICE)).isEqualTo(2);
        assertThat(correlationIds(claim("t2", 10))).containsExactly("a1", "a2");
    }

    @Test
    public void holdingAndDiscardingLeaveEntriesOfSomeTypesAlone() {
        enqueue(ALICE, "a1");
        SsfOutboxEntry aboutTheStream = this.store
            .enqueue(SsfOutboxEntry.builder(ALICE, "a2", "urn:example:about-the-stream", "set").build());
        enqueue(BOB, "b1");

        assertThat(this.store.hold(ALICE, Set.of("urn:example:about-the-stream", "urn:example:other"))).isEqualTo(1);
        assertThat(this.store.find(aboutTheStream.id()).orElseThrow().status()).isEqualTo(SsfOutboxStatus.PENDING);
        assertThat(this.store.count(ALICE, SsfOutboxStatus.HELD)).isEqualTo(1);
        // again, as for every later change of a paused stream
        assertThat(this.store.hold(ALICE, Set.of("urn:example:about-the-stream"))).isZero();

        assertThat(this.store.discardQueued(ALICE, Set.of("urn:example:about-the-stream"))).isEqualTo(1);
        assertThat(this.store.find(aboutTheStream.id())).isPresent();
        assertThat(this.store.count(ALICE, SsfOutboxStatus.HELD)).isZero();
        assertThat(this.store.count(BOB, SsfOutboxStatus.PENDING)).isEqualTo(1);
        // without an exception everything goes
        assertThat(this.store.discardQueued(ALICE)).isEqualTo(1);
    }

    /**
     * An entry a tick holds is not held with the others when its stream is paused: a push
     * may be under way for it, and what the tick says of it afterwards has to count, or a
     * SET the receiver has would be pushed again when the stream is enabled. One whose
     * tick is gone, its claim run out, is held.
     */
    @Test
    public void holdingLeavesAnEntryToTheTickThatHasItUntilTheClaimHasRunOut() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        claim("t1", 1);
        enqueue(ALICE, "a2");
        assertThat(this.store.hold(ALICE)).isEqualTo(1);
        assertThat(this.store.findClaimed(entry.id(), "t1")).isPresent();
        assertThat(this.store.find(entry.id()).orElseThrow().status()).isEqualTo(SsfOutboxStatus.PENDING);
        // the push went well, and the tick says so
        assertThat(this.store.markDelivered(entry.id(), "t1")).isPresent();
        assertThat(this.store.count(ALICE, SsfOutboxStatus.DELIVERED)).isEqualTo(1);
        assertThat(this.store.count(ALICE, SsfOutboxStatus.HELD)).isEqualTo(1);

        assertThat(this.store.release(ALICE)).isEqualTo(1);
        SsfOutboxEntry abandoned = claim("t2", 1).get(0);
        this.clock.advance(LEASE.plusSeconds(1));
        assertThat(this.store.hold(ALICE)).isEqualTo(1);
        assertThat(this.store.find(abandoned.id()).orElseThrow().status()).isEqualTo(SsfOutboxStatus.HELD);
        assertThat(this.store.markDelivered(abandoned.id(), "t2")).isEmpty();
    }

    @Test
    public void discardingRemovesWhatWaitsAndNothingElse() {
        SsfOutboxEntry delivered = enqueue(ALICE, "a1");
        claim("t1", 10);
        this.store.markDelivered(delivered.id(), "t1");
        SsfOutboxEntry pending = enqueue(ALICE, "a2");
        this.store.enqueue(
                SsfOutboxEntry.builder(ALICE, "a3", "urn:example:event", "set").status(SsfOutboxStatus.HELD).build());
        enqueue(BOB, "b1");

        assertThat(this.store.discardQueued(ALICE)).isEqualTo(2);
        assertThat(this.store.find(pending.id())).isEmpty();
        assertThat(this.store.find(delivered.id())).isPresent();
        assertThat(this.store.count(BOB, SsfOutboxStatus.PENDING)).isEqualTo(1);
        // what was discarded can be queued again
        assertThat(enqueue(ALICE, "a2").status()).isEqualTo(SsfOutboxStatus.PENDING);
    }

    /**
     * Whether two kinds that differ in case only are one kind is not for the place the
     * outbox is kept to say, a database that compares text without regard to case or one
     * that does not: a kind is kept in lower case, and is found however it is written.
     */
    @Test
    public void kindIsTheSameHoweverItIsWritten() {
        SsfOutboxOwner written = new SsfOutboxOwner("APP-Mail", ALICE.issuer(), ALICE.name());
        assertThat(written.kind()).isEqualTo("app-mail");
        assertThat(written).isEqualTo(written.withKind("app-MAIL"));
        assertThat(SsfOutboxSettings.builder("APP-Mail").build().kind()).isEqualTo("app-mail");
        assertThatIllegalArgumentException().isThrownBy(() -> SsfOutboxKinds.of(" "));

        SsfOutboxEntry entry = enqueue(written, "m1");
        assertThat(entry.kind()).isEqualTo("app-mail");
        assertThat(this.store.find(entry.id()).orElseThrow().kind()).isEqualTo("app-mail");
        // one entry for the owner, not a second one of another kind
        assertThat(this.store.enqueueIfAbsent(
                SsfOutboxEntry.builder(written.withKind("app-mail"), "m1", "urn:example:event", "set").build()))
            .isEmpty();
        for (String kind : List.of("app-mail", "APP-MAIL", "App-Mail")) {
            assertThat(this.store.countByStatus(kind, null)).as(kind)
                .containsOnly(Map.entry(SsfOutboxStatus.PENDING, 1L));
            assertThat(this.store.findByStatus(kind, null, SsfOutboxStatus.PENDING, 10)).as(kind).hasSize(1);
            assertThat(this.store.count(written.withKind(kind), SsfOutboxStatus.PENDING)).as(kind).isEqualTo(1);
        }
        assertThat(this.store.countByStatus(SsfOutboxKinds.PUSH, null)).isEmpty();
        assertThat(correlationIds(this.store.claimDue(new SsfOutboxClaim("APP-MAIL", null, "t1", LEASE, 10, 0))))
            .containsExactly("m1");
        assertThat(this.store.markDelivered(entry.id(), "t1")).isPresent();
        assertThat(this.store.purge("App-Mail", null, SsfOutboxStatus.DELIVERED, this.clock.instant().plusSeconds(1)))
            .isEqualTo(1);
    }

    @Test
    public void whatWaitsChangesItsKindWithItsStream() {
        SsfOutboxOwner polled = ALICE.withKind(SsfOutboxKinds.POLL);
        enqueue(polled, "a1");
        enqueue(polled, "a2");
        enqueue(BOB.withKind(SsfOutboxKinds.POLL), "b1");
        assertThat(this.store.changeKind(polled, SsfOutboxKinds.PUSH)).isEqualTo(2);
        assertThat(this.store.count(polled, SsfOutboxStatus.PENDING)).isZero();
        assertThat(correlationIds(claim("t1", 10))).containsExactly("a1", "a2");
        assertThat(this.store.changeKind(ALICE, SsfOutboxKinds.PUSH)).isZero();
    }

    /**
     * An entry a tick holds does not change its kind with its stream: a push may be under
     * way for it, and what the tick says of it afterwards has to count, or the SET would
     * be delivered the other way as well. One whose tick is gone, its claim run out, goes
     * with the others.
     */
    @Test
    public void entryATickHoldsKeepsItsKindWhenItsStreamChangesUntilTheClaimHasRunOut() {
        enqueue(ALICE, "a1");
        SsfOutboxEntry held = claim("t1", 1).get(0);
        enqueue(ALICE, "a2");
        SsfOutboxOwner polled = ALICE.withKind(SsfOutboxKinds.POLL);
        assertThat(this.store.changeKind(ALICE, SsfOutboxKinds.POLL)).isEqualTo(1);
        assertThat(correlationIds(this.store.findPending(polled, 10))).containsExactly("a2");
        // the push went well, and the tick says so
        assertThat(this.store.markDelivered(held.id(), "t1")).isPresent();
        assertThat(this.store.count(ALICE, SsfOutboxStatus.DELIVERED)).isEqualTo(1);

        enqueue(ALICE, "a3");
        claim("t2", 1);
        this.clock.advance(LEASE.plusSeconds(1));
        assertThat(this.store.changeKind(ALICE, SsfOutboxKinds.POLL)).isEqualTo(1);
        assertThat(correlationIds(this.store.findPending(polled, 10))).containsExactly("a2", "a3");
    }

    /**
     * A tick that finds an entry it holds to be of a stream that is not pushed to any
     * more hands it over with the others, and the entry is not that tick's any more.
     */
    @Test
    public void entryATickHoldsIsHandedOverAndIsNotThatTicksAnyMore() {
        enqueue(ALICE, "a1");
        SsfOutboxEntry held = claim("t1", 10).get(0);
        assertThat(this.store.handOver(ALICE, SsfOutboxKinds.POLL)).isEqualTo(1);
        // what the tick says of it afterwards changes nothing
        assertThat(this.store.defer(held.id(), "t1", this.clock.instant().plusSeconds(5), "handed over")).isEmpty();
        assertThat(this.store.markDeadLetter(held.id(), "t1", "orphaned", false)).isEmpty();
        SsfOutboxOwner polled = ALICE.withKind(SsfOutboxKinds.POLL);
        assertThat(correlationIds(this.store.findPending(polled, 10))).containsExactly("a1");
        assertThat(this.store.count(polled, SsfOutboxStatus.PENDING)).isEqualTo(1);
        assertThat(claim("t2", 10)).isEmpty();
        assertThat(this.store.handOver(polled, SsfOutboxKinds.POLL)).isZero();
    }

    @Test
    public void pendingEntriesAreReadWhetherOrNotTheyAreDue() {
        SsfOutboxOwner polled = ALICE.withKind(SsfOutboxKinds.POLL);
        enqueue(polled, "a1");
        this.store.enqueue(SsfOutboxEntry.builder(polled, "a2", "urn:example:event", "set")
            .nextAttemptAt(this.clock.instant().plusSeconds(3600))
            .build());
        enqueue(polled, "a3");
        assertThat(correlationIds(this.store.findPending(polled, 2))).containsExactly("a1", "a2");
        assertThat(this.store.findPending(polled, 0)).isEmpty();
        assertThat(this.store.count(polled, SsfOutboxStatus.PENDING)).isEqualTo(3);
        // reading claims nothing
        assertThat(this.store.findPending(polled, 10)).allMatch((entry) -> entry.claimToken() == null);
    }

    @Test
    public void acknowledgingTouchesPendingEntriesOfTheOwnerOnly() {
        SsfOutboxOwner alice = ALICE.withKind(SsfOutboxKinds.POLL);
        SsfOutboxOwner bob = BOB.withKind(SsfOutboxKinds.POLL);
        SsfOutboxEntry own = enqueue(alice, "a1");
        SsfOutboxEntry others = enqueue(bob, "b1");

        assertThat(this.store.acknowledge(alice, List.of("b1", "unknown"))).isEmpty();
        assertThat(this.store.find(others.id()).orElseThrow().status()).isEqualTo(SsfOutboxStatus.PENDING);

        assertThat(this.store.acknowledge(alice, List.of("a1", "unknown"))).containsExactly("a1");
        SsfOutboxEntry acknowledged = this.store.find(own.id()).orElseThrow();
        assertThat(acknowledged.status()).isEqualTo(SsfOutboxStatus.DELIVERED);
        assertThat(acknowledged.settledAt()).isEqualTo(this.clock.instant());
        // once only
        assertThat(this.store.acknowledge(alice, List.of("a1"))).isEmpty();
        assertThat(this.store.acknowledge(alice, null)).isEmpty();
    }

    @Test
    public void rejectedEntriesAreGivenUpWithTheReason() {
        SsfOutboxOwner alice = ALICE.withKind(SsfOutboxKinds.POLL);
        SsfOutboxEntry entry = enqueue(alice, "a1");
        enqueue(BOB.withKind(SsfOutboxKinds.POLL), "b1");
        // the entries as they are now, for whoever is told of them
        List<SsfOutboxEntry> refused = this.store.reject(alice, Map.of("a1", "invalid_key", "b1", "not yours"));
        assertThat(refused).extracting(SsfOutboxEntry::correlationId).containsExactly("a1");
        assertThat(refused.get(0).status()).isEqualTo(SsfOutboxStatus.DEAD_LETTER);
        assertThat(refused.get(0).deadLetterCause()).isEqualTo(DeadLetterCause.RECEIVER_ERROR);
        SsfOutboxEntry rejected = this.store.find(entry.id()).orElseThrow();
        assertThat(rejected.status()).isEqualTo(SsfOutboxStatus.DEAD_LETTER);
        assertThat(rejected.lastError()).isEqualTo("invalid_key");
        assertThat(this.store.findPending(alice, 10)).isEmpty();
    }

    @Test
    public void entriesThatWaitedTooLongAreGivenUp() {
        enqueue(ALICE, "old");
        this.store.enqueue(SsfOutboxEntry.builder(ALICE, "old-held", "urn:example:event", "set")
            .status(SsfOutboxStatus.HELD)
            .build());
        this.clock.advance(Duration.ofDays(2));
        enqueue(ALICE, "young");

        List<SsfOutboxEntry> expired = this.store.expireQueued(SsfOutboxKinds.PUSH, ISSUER,
                this.clock.instant().minus(Duration.ofDays(1)), 10, "too old");
        assertThat(correlationIds(expired)).containsExactlyInAnyOrder("old", "old-held");
        assertThat(expired)
            .allMatch((entry) -> entry.status() == SsfOutboxStatus.DEAD_LETTER && "too old".equals(entry.lastError()));
        assertThat(this.store.count(ALICE, SsfOutboxStatus.PENDING)).isEqualTo(1);
        assertThat(this.store.expireQueued(SsfOutboxKinds.PUSH, null, this.clock.instant().plusSeconds(1), 10, "again"))
            .extracting(SsfOutboxEntry::correlationId)
            .containsExactly("young");
    }

    @Test
    public void entryGivenUpForItsAgeOrByItsReceiverIsKeptFromThenOn() {
        SsfOutboxEntry old = enqueue(ALICE, "a1");
        SsfOutboxEntry refused = enqueue(ALICE.withKind(SsfOutboxKinds.POLL), "p1");
        this.clock.advance(Duration.ofDays(3));
        Instant givenUp = this.clock.instant();
        assertThat(this.store.expireQueued(SsfOutboxKinds.PUSH, null, givenUp, 10, "too old")).hasSize(1);
        assertThat(this.store.reject(ALICE.withKind(SsfOutboxKinds.POLL), Map.of("p1", "invalid_request")))
            .extracting(SsfOutboxEntry::correlationId)
            .containsExactly("p1");
        assertThat(this.store.find(old.id()).orElseThrow().settledAt()).isEqualTo(givenUp);
        assertThat(this.store.find(refused.id()).orElseThrow().settledAt()).isEqualTo(givenUp);
        // and it says why, as a value: for its age, or because its receiver said so
        assertThat(this.store.find(old.id()).orElseThrow().deadLetterCause())
            .isEqualTo(DeadLetterCause.PENDING_MAX_AGE);
        assertThat(this.store.find(refused.id()).orElseThrow().deadLetterCause())
            .isEqualTo(DeadLetterCause.RECEIVER_ERROR);

        // not by when it was queued, three days ago
        Instant aDayAgo = givenUp.minus(Duration.ofDays(1));
        assertThat(this.store.purge(SsfOutboxKinds.PUSH, null, SsfOutboxStatus.DEAD_LETTER, aDayAgo)).isZero();
        assertThat(this.store.purge(SsfOutboxKinds.POLL, null, SsfOutboxStatus.DEAD_LETTER, aDayAgo)).isZero();
        this.clock.advance(Duration.ofMinutes(1));
        assertThat(this.store.purge(SsfOutboxKinds.PUSH, null, SsfOutboxStatus.DEAD_LETTER, this.clock.instant()))
            .isEqualTo(1);
        assertThat(this.store.purge(SsfOutboxKinds.POLL, null, SsfOutboxStatus.DEAD_LETTER, this.clock.instant()))
            .isEqualTo(1);
    }

    @Test
    public void entryThatIsGivenUpKeepsWhyUntilItIsQueuedAgain() {
        SsfOutboxEntry exhausted = enqueue(ALICE, "a1");
        SsfOutboxEntry refused = enqueue(BOB, "b1");
        SsfOutboxEntry delivered = enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, ISSUER, "carol"), "c1");
        claim("t1", 10);
        this.store.markDeadLetter(exhausted.id(), "t1", "HTTP 503", true, DeadLetterCause.ATTEMPTS_EXHAUSTED);
        // without a cause: the destination refused it
        this.store.markDeadLetter(refused.id(), "t1", "HTTP 400 invalid_key", true);
        this.store.markDelivered(delivered.id(), "t1");

        assertThat(this.store.find(exhausted.id()).orElseThrow().deadLetterCause())
            .isEqualTo(DeadLetterCause.ATTEMPTS_EXHAUSTED);
        assertThat(this.store.find(refused.id()).orElseThrow().deadLetterCause()).isEqualTo(DeadLetterCause.HANDLER);
        // an entry that was delivered was not given up
        SsfOutboxEntry settled = this.store.find(delivered.id()).orElseThrow();
        assertThat(settled.status()).isEqualTo(SsfOutboxStatus.DELIVERED);
        assertThat(settled.deadLetterCause()).isNull();
        assertThat(settled.settledAt()).isNotNull();

        assertThat(this.store.requeue(SsfOutboxKinds.PUSH, List.of(exhausted.id()))).isEqualTo(1);
        SsfOutboxEntry again = this.store.find(exhausted.id()).orElseThrow();
        assertThat(again.status()).isEqualTo(SsfOutboxStatus.PENDING);
        assertThat(again.deadLetterCause()).isNull();
        assertThat(again.settledAt()).isNull();
    }

    @Test
    public void entryThatIsUnderWayIsNotGivenUpForItsAge() {
        enqueue(ALICE, "a1");
        claim("t1", 10);
        this.clock.advance(Duration.ofMinutes(1));
        assertThat(this.store.expireQueued(SsfOutboxKinds.PUSH, null, this.clock.instant(), 10, "too old")).isEmpty();
    }

    @Test
    public void settledEntriesAreRemovedAfterTheirTime() {
        SsfOutboxEntry delivered = enqueue(ALICE, "a1");
        SsfOutboxEntry dead = enqueue(ALICE, "a2");
        SsfOutboxEntry pending = enqueue(BOB, "b1");
        claim("t1", 2);
        this.store.markDelivered(delivered.id(), "t1");
        this.store.markDeadLetter(dead.id(), "t1", "refused", true);

        assertThat(this.store.purge(SsfOutboxKinds.PUSH, ISSUER, SsfOutboxStatus.DELIVERED, this.clock.instant()))
            .isZero();
        // an entry that was given up is kept from then on too, however long it waited
        assertThat(this.store.find(dead.id()).orElseThrow().settledAt()).isEqualTo(this.clock.instant());
        assertThat(this.store.purge(SsfOutboxKinds.PUSH, null, SsfOutboxStatus.DEAD_LETTER, this.clock.instant()))
            .isZero();
        this.clock.advance(Duration.ofHours(1));
        assertThat(this.store.purge(SsfOutboxKinds.PUSH, ISSUER, SsfOutboxStatus.DELIVERED, this.clock.instant()))
            .isEqualTo(1);
        assertThat(this.store.purge(SsfOutboxKinds.PUSH, null, SsfOutboxStatus.DEAD_LETTER, this.clock.instant()))
            .isEqualTo(1);
        assertThat(this.store.find(delivered.id())).isEmpty();
        assertThat(this.store.find(dead.id())).isEmpty();
        assertThat(this.store.find(pending.id())).isPresent();
        // an entry that was removed can be queued again
        assertThat(enqueue(ALICE, "a1").status()).isEqualTo(SsfOutboxStatus.PENDING);
    }

    @Test
    public void settledEntryIsQueuedAnewAsIfJustQueued() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        SsfOutboxEntry pending = enqueue(BOB, "b1");
        claim("t1", 10);
        this.store.recordFailure(entry.id(), "t1", this.clock.instant(), "HTTP 500");
        claim("t2", 10);
        this.store.markDeadLetter(entry.id(), "t2", "HTTP 500", true);
        this.clock.advance(Duration.ofHours(1));

        assertThat(this.store.requeue(SsfOutboxKinds.PUSH, List.of(entry.id(), pending.id(), "unknown"))).isEqualTo(1);
        SsfOutboxEntry requeued = this.store.find(entry.id()).orElseThrow();
        assertThat(requeued.status()).isEqualTo(SsfOutboxStatus.PENDING);
        assertThat(requeued.attempts()).isZero();
        assertThat(requeued.lastError()).isNull();
        assertThat(requeued.createdAt()).isEqualTo(this.clock.instant());
        assertThat(requeued.nextAttemptAt()).isEqualTo(this.clock.instant());
    }

    @Test
    public void entriesOfAStatusAreReadOldestFirstAndRemovedByAnOperator() {
        SsfOutboxEntry refused = enqueue(ALICE, "a1");
        SsfOutboxEntry gone = enqueue(BOB, "b1");
        SsfOutboxEntry other = enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, "https://other.example", "alice"), "o1");
        enqueue(ALICE, "a2");
        claim("t1", 3);
        this.store.markDeadLetter(refused.id(), "t1", "HTTP 400 invalid_request", true);
        this.store.markDeadLetter(gone.id(), "t1", "the stream is gone", false);
        this.store.markDeadLetter(other.id(), "t1", "refused", true);

        List<SsfOutboxEntry> dead = this.store.findByStatus(SsfOutboxKinds.PUSH, ISSUER, SsfOutboxStatus.DEAD_LETTER,
                10);
        assertThat(correlationIds(dead)).containsExactly("a1", "b1");
        assertThat(dead.get(0).lastError()).isEqualTo("HTTP 400 invalid_request");
        assertThat(this.store.findByStatus(SsfOutboxKinds.PUSH, null, SsfOutboxStatus.DEAD_LETTER, 10)).hasSize(3);
        assertThat(this.store.findByStatus(SsfOutboxKinds.PUSH, ISSUER, SsfOutboxStatus.DEAD_LETTER, 1)).hasSize(1);
        assertThat(this.store.findByStatus(SsfOutboxKinds.PUSH, ISSUER, SsfOutboxStatus.DEAD_LETTER, 0)).isEmpty();
        assertThat(this.store.findByStatus(SsfOutboxKinds.POLL, ISSUER, SsfOutboxStatus.DEAD_LETTER, 10)).isEmpty();
        assertThat(correlationIds(this.store.findByStatus(SsfOutboxKinds.PUSH, ISSUER, SsfOutboxStatus.PENDING, 10)))
            .containsExactly("a2");

        // of another kind, or unknown: nothing happens
        assertThat(this.store.delete(SsfOutboxKinds.POLL, List.of(refused.id()))).isZero();
        assertThat(this.store.delete(SsfOutboxKinds.PUSH, List.of(refused.id(), "unknown"))).isEqualTo(1);
        assertThat(this.store.find(refused.id())).isEmpty();
        assertThat(this.store.find(gone.id())).isPresent();
        // what was removed can be queued again
        assertThat(enqueue(ALICE, "a1").status()).isEqualTo(SsfOutboxStatus.PENDING);
    }

    @Test
    public void entriesAreCountedByStatus() {
        SsfOutboxEntry delivered = enqueue(ALICE, "a1");
        claim("t1", 10);
        this.store.markDelivered(delivered.id(), "t1");
        enqueue(ALICE, "a2");
        enqueue(BOB, "b1");
        enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, "https://other.example", "alice"), "o1");
        assertThat(this.store.countByStatus(SsfOutboxKinds.PUSH, ISSUER))
            .containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, 1L), Map.entry(SsfOutboxStatus.PENDING, 2L));
        assertThat(this.store.countByStatus(SsfOutboxKinds.PUSH, null)).containsEntry(SsfOutboxStatus.PENDING, 3L);
        assertThat(this.store.countByStatus(SsfOutboxKinds.POLL, null)).isEmpty();
    }

}
