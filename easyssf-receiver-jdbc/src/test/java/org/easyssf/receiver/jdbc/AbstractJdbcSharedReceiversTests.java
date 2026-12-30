package org.easyssf.receiver.jdbc;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.poll.SsfPoller;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfJtiDedupStore;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Several receivers (instances of one application) polling the same stream and sharing
 * the JDBC stores: a SET is handled by one of them and skipped by the others, and an
 * acknowledgement one instance could not deliver leaves with the next poll of another.
 */
abstract class AbstractJdbcSharedReceiversTests {

    /**
     * One transmitter per test: a static one would be shared by the subclasses for the
     * different databases and closed by the first of them to finish.
     */
    private TestTransmitter transmitter;

    private static final String PREFIX = JdbcSsfSchema.DEFAULT_TABLE_PREFIX;

    private SsfJdbcOperations jdbc;

    private final MutableClock clock = new MutableClock();

    private JdbcSsfJtiDedupStore dedupStore;

    private JdbcSsfPollAckStore ackStore;

    /**
     * Returns operations on an empty database: none of the tables of the tests exist.
     */
    protected abstract SsfJdbcOperations emptyDatabase();

    @BeforeEach
    void setUp() {
        this.transmitter = new TestTransmitter();
        this.jdbc = emptyDatabase();
        String database = this.jdbc.databaseProductName();
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.processedSetTable(PREFIX),
                JdbcSsfSchema.createProcessedSetTable(PREFIX, database), true, null);
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.pollAckTable(PREFIX),
                JdbcSsfSchema.createPollAckTable(PREFIX, database), true, null);
        this.dedupStore = dedupStore();
        this.ackStore = new JdbcSsfPollAckStore(this.jdbc, PREFIX);
    }

    @AfterEach
    void stopTransmitter() {
        this.transmitter.close();
    }

    @Test
    void setIsHandledOnceAndAcknowledgedByWhicheverInstancePollsNext() {
        Receiver a = receiver();
        Receiver b = receiver();
        String jti = queue("session-1");
        // a handles the SET, then loses the transmitter before the acknowledgement leaves
        a.afterHandling = () -> this.transmitter.setAvailable(false);

        assertThatIllegalStateException().isThrownBy(a.poller::pollNow);

        assertThat(a.handled).containsExactly(jti);
        assertThat(this.transmitter.acknowledgedSets()).isEmpty();
        // the acknowledgement waits in the shared store, visible to both instances
        assertThat(a.poller.getPendingAckCount()).isEqualTo(1);
        assertThat(b.poller.getPendingAckCount()).isEqualTo(1);

        // b polls: its request carries a's acknowledgement from the shared store, so the
        // transmitter
        // releases the SET before answering and b does not even see it
        this.transmitter.setAvailable(true);
        assertThat(b.poller.pollNow()).isZero();

        assertThat(b.handled).isEmpty();
        assertThat(this.transmitter.acknowledgedSets()).containsExactly(jti);
        assertThat(a.poller.getPendingAckCount()).isZero();
        assertThat(b.poller.getPendingAckCount()).isZero();
        assertThat(this.transmitter.queuedSetCount()).isZero();
    }

    @Test
    void setWithAJtiTheTableCannotKeepIsReportedAndNotDeliveredAgain() {
        Receiver receiver = receiver();
        // longer than the column of the jti, and an escaped surrogate without its pair
        // (RFC 8259, section 8.2), which is not text a database stores
        String oversized = "j".repeat(256);
        this.transmitter.queueSet(setWithJti(oversized));
        this.transmitter.queueSet(setWithJti("\\uD800"));
        // a SET listed under another key than its jti is reported under that key
        String oversizedKey = "k".repeat(300);
        this.transmitter.queueSet(oversizedKey, setWithJti("jti-0"));
        String fine = queue("session-2");

        receiver.poller.pollNow();

        assertThat(receiver.handled).containsExactly(fine);
        assertThat(this.transmitter.acknowledgedSets()).containsExactly(fine);
        assertThat(this.transmitter.reportedErrors()).containsOnlyKeys(oversized, "\uD800", oversizedKey);
        assertThat(receiver.poller.getLastPollError()).isNull();
        assertThat(this.ackStore.size(this.transmitter.issuer())).isZero();
        // nothing is delivered again
        assertThat(receiver.poller.pollNow()).isZero();
    }

    @Test
    void setListedUnderAnEmptyKeyIsReportedAndNotDeliveredAgain() {
        Receiver receiver = receiver();
        this.transmitter.queueSet("", "not-a-set");
        assertThat(receiver.poller.pollNow()).isEqualTo(1);
        assertThat(this.transmitter.reportedErrors()).containsOnlyKeys("");
        // Oracle Database takes an empty string for NULL: the store is not asked
        assertThat(this.ackStore.size(this.transmitter.issuer())).isZero();
        assertThat(receiver.poller.pollNow()).isZero();
    }

    @Test
    void setWithAJtiThatHoldsNulIsReportedAndNotDeliveredAgain() {
        Receiver receiver = receiver();
        // U+0000 is Unicode and JSON writes it, but PostgreSQL keeps it in no text column
        this.transmitter.queueSet(setWithJti("order-\\u0000-1"));
        String fine = queue("session-2");

        receiver.poller.pollNow();

        assertThat(receiver.handled).containsExactly(fine);
        assertThat(this.transmitter.acknowledgedSets()).containsExactly(fine);
        assertThat(this.transmitter.reportedErrors()).containsOnlyKeys("order-\u0000-1");
        assertThat(receiver.poller.getLastPollError()).isNull();
        assertThat(this.ackStore.size(this.transmitter.issuer())).isZero();
        assertThat(receiver.poller.pollNow()).isZero();
    }

    @Test
    void setListedUnderAnotherJtiThanItsOwnWhichHoldsNulIsReportedAndNotDeliveredAgain() {
        Receiver receiver = receiver();
        // the key is one the store keeps, the description of the error names the jti of
        // the SET, with U+0000, which PostgreSQL takes in no text column
        this.transmitter.queueSet("listed-1", setWithJti("order-\\u0000-1"));
        String fine = queue("session-2");

        receiver.poller.pollNow();

        assertThat(receiver.handled).containsExactly(fine);
        assertThat(this.transmitter.acknowledgedSets()).containsExactly(fine);
        assertThat(this.transmitter.reportedErrors()).containsOnlyKeys("listed-1");
        assertThat(this.transmitter.reportedErrors().get("listed-1")).asString()
            .contains("invalid_request", "order-\uFFFD-1");
        assertThat(receiver.poller.getLastPollError()).isNull();
        assertThat(this.ackStore.size(this.transmitter.issuer())).isZero();
        assertThat(receiver.poller.pollNow()).isZero();
    }

    @Test
    void setsWhoseJtiDifferOnlyInCaseAreAllHandledAndAcknowledged() {
        Receiver receiver = receiver();
        // RFC 7519, section 4.1.7: a jti is case-sensitive. A table that compares
        // without regard to case, as MySQL does by default, would take the second SET
        // for the first, skip its handlers and acknowledge it
        this.transmitter.queueSet(setWithJti("order-A"));
        this.transmitter.queueSet(setWithJti("order-a"));
        this.transmitter.queueSet(setWithJti("order-b"));

        receiver.poller.pollNow();
        receiver.poller.pollNow();

        assertThat(receiver.handled).containsExactly("order-A", "order-a", "order-b");
        assertThat(this.transmitter.acknowledgedSets()).containsExactlyInAnyOrder("order-A", "order-a", "order-b");
        assertThat(this.ackStore.size(this.transmitter.issuer())).isZero();
    }

    @Test
    void errorReportOfOneInstanceLeavesWithTheNextPollOfAnother() {
        Receiver a = receiver();
        Receiver b = receiver();
        String jti = queue("session-1");
        this.transmitter.queueSet("broken", "not-a-set");
        a.afterHandling = () -> this.transmitter.setAvailable(false);

        assertThatIllegalStateException().isThrownBy(a.poller::pollNow);
        assertThat(this.transmitter.reportedErrors()).isEmpty();

        this.transmitter.setAvailable(true);
        b.poller.pollNow();

        assertThat(this.transmitter.acknowledgedSets()).containsExactly(jti);
        assertThat(this.transmitter.reportedErrors()).containsOnlyKeys("broken");
        assertThat(b.handled).isEmpty();
    }

    @Test
    void setDeliveredAgainLaterIsNotHandledTwiceByAnyInstance() {
        Receiver a = receiver();
        Receiver b = receiver();
        String set = this.transmitter.set("CaepSessionRevoked", SsfSubjectIdentifiers.opaque("session-1"));
        String jti = jti(set);
        this.transmitter.queueSet(set);
        assertThat(a.poller.pollNow()).isEqualTo(1);
        assertThat(this.transmitter.acknowledgedSets()).containsExactly(jti);

        // the transmitter delivers the same SET once more, to the other instance
        this.transmitter.queueSet(jti, set);
        assertThat(b.poller.pollNow()).isEqualTo(1);

        assertThat(a.handled).containsExactly(jti);
        assertThat(b.handled).isEmpty();
        assertThat(this.transmitter.acknowledgedSets()).containsExactly(jti, jti);
    }

    @Test
    void setBeingHandledByOneInstanceIsNeitherHandledNorAcknowledgedByAnother() throws Exception {
        Receiver a = receiver();
        Receiver b = receiver();
        String jti = queue("session-1");
        CountDownLatch aIsHandling = new CountDownLatch(1);
        CountDownLatch bHasPolled = new CountDownLatch(1);
        // a's handler blocks until b has polled, then fails
        a.afterHandling = () -> {
            aIsHandling.countDown();
            try {
                assertThat(bHasPolled.await(10, TimeUnit.SECONDS)).isTrue();
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("store is down");
        };
        Thread aPolls = Thread.ofVirtual().start(() -> {
            try {
                a.poller.pollNow();
            }
            catch (RuntimeException ex) {
                // the failed handler leaves the SET unacknowledged
            }
        });
        assertThat(aIsHandling.await(10, TimeUnit.SECONDS)).isTrue();

        // b receives the SET while a is still on it: in progress, neither handled nor
        // acknowledged
        assertThat(b.poller.pollNow()).isEqualTo(1);
        assertThat(b.handled).isEmpty();
        assertThat(transmitter.acknowledgedSets()).isEmpty();
        bHasPolled.countDown();
        aPolls.join(Duration.ofSeconds(10));
        assertThat(transmitter.acknowledgedSets()).isEmpty();

        // the redelivery is handled, by whichever instance polls
        assertThat(b.poller.pollNow()).isEqualTo(1);
        assertThat(b.handled).containsExactly(jti);
        assertThat(transmitter.acknowledgedSets()).containsExactly(jti);
    }

    @Test
    void setHandledByAnInstanceThatDiedBeforeRecordingTheSuccessIsHandledAgainAfterTheLease() {
        // a's instance dies between its handler's side effects and the record of the
        // success
        Receiver a = receiver(new SsfJtiDedupStore() {
            @Override
            public Claim claim(SsfEventToken eventToken) {
                return AbstractJdbcSharedReceiversTests.this.dedupStore.claim(eventToken);
            }

            @Override
            public void processed(SsfEventToken eventToken, Claim claim) {
                throw new IllegalStateException("the instance died");
            }

            @Override
            public void forget(SsfEventToken eventToken, Claim claim) {
                AbstractJdbcSharedReceiversTests.this.dedupStore.forget(eventToken, claim);
            }
        });
        Receiver b = receiver(dedupStore());
        String jti = queue("session-1");

        // the failure does not end the poll, the SETs that came with this one are
        // processed all the same; it is not acknowledged
        assertThat(a.poller.pollNow()).isEqualTo(1);
        assertThat(a.handled).containsExactly(jti);
        assertThat(this.transmitter.acknowledgedSets()).isEmpty();
        assertThat(state(jti)).isEqualTo("IN_PROGRESS");

        // within the lease: b leaves the SET alone
        assertThat(b.poller.pollNow()).isEqualTo(1);
        assertThat(b.handled).isEmpty();
        assertThat(this.transmitter.acknowledgedSets()).isEmpty();

        // after the lease: b takes the claim over and handles the SET a second time, at
        // least once
        this.clock.advance(Duration.ofSeconds(61));
        assertThat(b.poller.pollNow()).isEqualTo(1);
        assertThat(b.handled).containsExactly(jti);
        assertThat(this.transmitter.acknowledgedSets()).containsExactly(jti);
        assertThat(state(jti)).isEqualTo("PROCESSED");
        // handled twice in total, with the same idempotency key both times
        assertThat(a.keys).containsExactlyElementsOf(b.keys);
    }

    @Test
    void lateFailureOfTheFirstInstanceDoesNotForgetTheSetTheSecondHandledAfterTheLease() throws Exception {
        Receiver a = receiver();
        Receiver b = receiver();
        String jti = queue("session-1");
        CountDownLatch aIsHandling = new CountDownLatch(1);
        CountDownLatch bHasHandled = new CountDownLatch(1);
        // a's handler outlives the lease, then fails
        a.afterHandling = () -> {
            aIsHandling.countDown();
            try {
                assertThat(bHasHandled.await(10, TimeUnit.SECONDS)).isTrue();
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("store is down");
        };
        Thread aPolls = Thread.ofVirtual().start(() -> {
            try {
                a.poller.pollNow();
            }
            catch (RuntimeException ex) {
                // the failed handler leaves the SET unacknowledged by a
            }
        });
        assertThat(aIsHandling.await(10, TimeUnit.SECONDS)).isTrue();

        // the lease expires while a is still on the SET: b takes it over and handles it
        this.clock.advance(Duration.ofSeconds(61));
        assertThat(b.poller.pollNow()).isEqualTo(1);
        assertThat(b.handled).containsExactly(jti);
        assertThat(this.transmitter.acknowledgedSets()).containsExactly(jti);
        assertThat(state(jti)).isEqualTo("PROCESSED");

        // a's late failure must not forget b's success
        bHasHandled.countDown();
        aPolls.join(Duration.ofSeconds(10));
        assertThat(state(jti)).isEqualTo("PROCESSED");
        assertThat(this.dedupStore.claim(token(jti))).isEqualTo(SsfJtiDedupStore.Claim.processed());
    }

    @Test
    void handlerThatOutlivesTheLeaseKeepsTheSetWhenTheClaimIsRenewed() throws Exception {
        Receiver a = receiver();
        a.processor.setClaimRenewal(Duration.ofMillis(100));
        Receiver b = receiver();
        String jti = queue("session-1");
        CountDownLatch aIsHandling = new CountDownLatch(1);
        CountDownLatch bHasPolled = new CountDownLatch(1);
        a.afterHandling = () -> {
            aIsHandling.countDown();
            try {
                assertThat(bHasPolled.await(10, TimeUnit.SECONDS)).isTrue();
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        };
        Thread aPolls = Thread.ofVirtual().start(a.poller::pollNow);
        try {
            assertThat(aIsHandling.await(10, TimeUnit.SECONDS)).isTrue();

            // the lease passes while a is still on the SET, but a renews its claim
            this.clock.advance(Duration.ofSeconds(61));
            Thread.sleep(500);
            assertThat(b.poller.pollNow()).isEqualTo(1);
            assertThat(b.handled).isEmpty();
            assertThat(this.transmitter.acknowledgedSets()).isEmpty();
            assertThat(state(jti)).isEqualTo("IN_PROGRESS");

            // a finishes: its success counts, with the renewed claim
            bHasPolled.countDown();
            aPolls.join(Duration.ofSeconds(10));
            assertThat(a.handled).containsExactly(jti);
            assertThat(this.transmitter.acknowledgedSets()).containsExactly(jti);
            assertThat(state(jti)).isEqualTo("PROCESSED");
        }
        finally {
            a.processor.close();
        }
    }

    @Test
    void setClaimedByAnInstanceThatDiedBeforeItsHandlerRanIsHandledAfterTheLease() {
        Receiver b = receiver(dedupStore());
        String jti = queue("session-1");
        // the dead instance's claim, left behind in the shared table
        assertThat(this.dedupStore.claim(token(jti)).isNew()).isTrue();

        assertThat(b.poller.pollNow()).isEqualTo(1);
        assertThat(b.handled).isEmpty();
        assertThat(this.transmitter.acknowledgedSets()).isEmpty();

        this.clock.advance(Duration.ofSeconds(61));
        assertThat(b.poller.pollNow()).isEqualTo(1);
        assertThat(b.handled).containsExactly(jti);
        assertThat(this.transmitter.acknowledgedSets()).containsExactly(jti);
    }

    @Test
    void concurrentClaimsOfOneSetYieldExactlyOneNew() throws Exception {
        String jti = "jti-concurrent";
        assertThat(claimConcurrently(jti, 8)).hasSize(1);
        assertThat(state(jti)).isEqualTo("IN_PROGRESS");

        // the lease expired: exactly one of the concurrent take-overs wins
        this.clock.advance(Duration.ofSeconds(61));
        List<SsfJtiDedupStore.Claim> takenOver = claimConcurrently(jti, 8);
        assertThat(takenOver).hasSize(1);

        this.dedupStore.processed(token(jti), takenOver.get(0));
        assertThat(claimConcurrently(jti, 8)).isEmpty();
        assertThat(state(jti)).isEqualTo("PROCESSED");
    }

    /**
     * Claims the SET from several threads at the same moment, each with a store of its
     * own.
     * @return the claims that came back NEW
     */
    private List<SsfJtiDedupStore.Claim> claimConcurrently(String jti, int threads) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<SsfJtiDedupStore.Claim>> claims = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                JdbcSsfJtiDedupStore store = dedupStore();
                claims.add(executor.submit(() -> {
                    start.await();
                    return store.claim(token(jti));
                }));
            }
            start.countDown();
            List<SsfJtiDedupStore.Claim> results = new ArrayList<>();
            for (Future<SsfJtiDedupStore.Claim> claim : claims) {
                results.add(claim.get(30, TimeUnit.SECONDS));
            }
            assertThat(results).doesNotContain((SsfJtiDedupStore.Claim) null);
            return results.stream().filter(SsfJtiDedupStore.Claim::isNew).toList();
        }
    }

    private JdbcSsfJtiDedupStore dedupStore() {
        JdbcSsfJtiDedupStore store = new JdbcSsfJtiDedupStore(this.jdbc, PREFIX);
        store.setClock(this.clock);
        return store;
    }

    private String state(String jti) {
        // as the store writes it into the column
        String stored = JdbcSsfIdentifiers.of(this.jdbc.databaseProductName()).stored(jti);
        return this.jdbc
            .query("SELECT STATE FROM EASYSSF_PROCESSED_SET WHERE JTI = ?", (row) -> row.getString(1), stored)
            .get(0);
    }

    private SsfEventToken token(String jti) {
        return new SsfEventToken(jti, this.transmitter.issuer(), Instant.EPOCH, List.of(), Map.of(), null, null,
                Map.of());
    }

    private Receiver receiver() {
        return receiver(this.dedupStore);
    }

    private Receiver receiver(SsfJtiDedupStore dedupStore) {
        Receiver receiver = new Receiver();
        SsfHttpClient http = new JdkSsfHttpClient();
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(this.transmitter.issuer(), transmitter::jwksUri, http);
        SsfEventHandler handler = (eventContext) -> {
            receiver.handled.add(eventContext.eventToken().jti());
            receiver.keys.add(eventContext.idempotencyKey());
            receiver.afterHandling.run();
        };
        receiver.processor = new SsfSetProcessor(verifier, dedupStore, List.of(handler));
        receiver.poller = new SsfPoller(http, () -> TestTransmitter.ACCESS_TOKEN,
                () -> URI.create(this.transmitter.pollUri()), receiver.processor);
        receiver.poller.setAckStore(this.ackStore);
        receiver.poller.setTransmitter(this.transmitter.issuer());
        receiver.poller.setFlushOnStop(false);
        return receiver;
    }

    /**
     * A SET with the given {@code jti}, signed as the JSON text it is given as.
     * @param jtiJson the {@code jti} as it stands between the quotes of a JSON string
     */
    private String setWithJti(String jtiJson) {
        return this.transmitter.signSet("{\"iss\":\"" + this.transmitter.issuer() + "\",\"jti\":\"" + jtiJson
                + "\",\"iat\":" + Instant.now().getEpochSecond() + ",\"aud\":\"" + TestTransmitter.AUDIENCE
                + "\",\"sub_id\":{\"format\":\"opaque\",\"id\":\"session-0\"},\"events\":{\""
                + SsfEventTypes.CAEP_SESSION_REVOKED + "\":{\"event_timestamp\":" + Instant.now().getEpochSecond()
                + "}}}");
    }

    private String queue(String sessionId) {
        String set = this.transmitter.set("CaepSessionRevoked", SsfSubjectIdentifiers.opaque(sessionId));
        this.transmitter.queueSet(set);
        return jti(set);
    }

    /**
     * The {@code jti} of a SET, read from its payload without a JOSE library: this module
     * does not read Nimbus on the module path.
     */
    private static String jti(String encodedSet) {
        String payload = new String(Base64.getUrlDecoder().decode(encodedSet.split("\\.")[1]), StandardCharsets.UTF_8);
        Matcher jti = Pattern.compile("\"jti\"\\s*:\\s*\"([^\"]+)\"").matcher(payload);
        assertThat(jti.find()).isTrue();
        return jti.group(1);
    }

    /**
     * One instance of the application: its poller and what its handler saw.
     */
    private static final class Receiver {

        private SsfSetProcessor processor;

        private SsfPoller poller;

        private final List<String> handled = new ArrayList<>();

        private final List<String> keys = new ArrayList<>();

        /** runs after a SET was handled, before it is acknowledged */
        private Runnable afterHandling = () -> {
        };

    }

    /**
     * A clock the tests move forward past the lease; it starts at the real time so that
     * the SETs of the transmitter are not in the future.
     */
    private static final class MutableClock extends Clock {

        private Instant now = Instant.now();

        void advance(Duration duration) {
            this.now = this.now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return this.now;
        }

    }

}
