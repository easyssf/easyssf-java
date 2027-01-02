package org.easyssf.transmitter.jdbc;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;

import org.easyssf.core.jdbc.DataSourceSsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcException;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcRowMapper;
import org.easyssf.transmitter.contract.SsfOutboxStoreContract;
import org.easyssf.transmitter.contract.TestClock;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.outbox.SsfOutboxClaim;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The outbox on H2: what every outbox store has to do, and what a table adds to that. The
 * classes that extend this run the same on the other databases.
 */
class JdbcSsfOutboxStoreTests extends SsfOutboxStoreContract {

    private SsfJdbcOperations jdbc;

    protected TestDatabase database() {
        return TestDatabase.H2;
    }

    @Override
    protected SsfOutboxStore createStore(TestClock clock) {
        this.jdbc = database().withTables();
        return new JdbcSsfOutboxStore(this.jdbc, SsfJdbcDialect.of(this.jdbc.databaseProductName()),
                JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX, clock);
    }

    /**
     * A SET an application queues in a transaction of its own is a row that is written
     * and not committed until that transaction ends. With its default isolation SQL
     * Server has a query wait for such a row, which stopped the delivery of every stream.
     */
    @Test
    void lookThroughTheOutboxDoesNotWaitForATransactionThatQueuedASet() throws Exception {
        SsfOutboxEntry committed = enqueue(ALICE, "committed");
        enqueue(BOB, "of-bob");
        ExecutorService other = Executors.newSingleThreadExecutor();
        try (Connection connection = database().current().getConnection()) {
            connection.setAutoCommit(false);
            try {
                // the store of the application, on the connection of its transaction
                Connection kept = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] { Connection.class }, (proxy, method, args) -> {
                            if (method.getName().equals("close")) {
                                return null;
                            }
                            try {
                                return method.invoke(connection, args);
                            }
                            catch (InvocationTargetException ex) {
                                throw ex.getCause();
                            }
                        });
                DataSource transaction = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] { DataSource.class },
                        (proxy, method, args) -> method.getName().equals("getConnection") ? kept : null);
                SsfJdbcOperations inTransaction = new DataSourceSsfJdbcOperations(transaction);
                new JdbcSsfOutboxStore(inTransaction, SsfJdbcDialect.of(this.jdbc.databaseProductName()),
                        JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX, this.clock)
                    .enqueue(SsfOutboxEntry.builder(ALICE, "not-committed", "urn:example:event", "set").build());

                Future<List<Object>> looked = other.submit(() -> {
                    List<SsfOutboxEntry> claimed = claim("t1", 10);
                    this.store.releaseClaims(claimed.stream().map(SsfOutboxEntry::id).toList(), "t1");
                    return List.of(claimed.stream().map(SsfOutboxEntry::correlationId).toList(),
                            this.store.findPending(ALICE, 10).stream().map(SsfOutboxEntry::id).toList(),
                            this.store.count(ALICE, SsfOutboxStatus.PENDING),
                            this.store.countByStatus(SsfOutboxKinds.PUSH, null).get(SsfOutboxStatus.PENDING),
                            this.store
                                .expireQueued(SsfOutboxKinds.PUSH, null, this.clock.instant().minusSeconds(3600), 10,
                                        "too old")
                                .size());
                });
                // what is committed, and nothing of the transaction that is open
                assertThat(looked.get(10, TimeUnit.SECONDS)).containsExactly(List.of("committed", "of-bob"),
                        List.of(committed.id()), 1L, 2L, 0);
            }
            finally {
                connection.rollback();
                connection.setAutoCommit(true);
            }
        }
        finally {
            other.shutdownNow();
        }
    }

    @Test
    void identifiersThatDifferInCaseOnlyAreDifferentEntries() {
        // the default collations of MySQL and MariaDB take them for the same
        SsfOutboxEntry lower = enqueue(ALICE, "jti-a");
        SsfOutboxEntry upper = enqueue(ALICE, "JTI-A");
        assertThat(upper.id()).isNotEqualTo(lower.id());
        SsfOutboxEntry other = enqueue(new SsfOutboxOwner(SsfOutboxKinds.PUSH, ISSUER, "ALICE"), "jti-a");
        assertThat(other.id()).isNotEqualTo(lower.id());
        assertThat(this.store.count(ALICE, SsfOutboxStatus.PENDING)).isEqualTo(2);
        assertThat(this.store.acknowledge(ALICE, List.of("Jti-A"))).isEmpty();
    }

    @Test
    void issuerOfAnyLengthIsKept() {
        String issuer = "https://transmitter.example/tenants/" + "t".repeat(1500);
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.PUSH, issuer, "alice");
        SsfOutboxEntry entry = enqueue(owner, "a1");
        assertThat(entry.issuer()).isEqualTo(issuer);
        assertThat(this.store.findPending(owner, 10)).hasSize(1);
        assertThat(this.store.findPending(ALICE, 10)).isEmpty();
    }

    @Test
    void longErrorIsCutToWhatTheColumnHolds() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        claim("t1", 10);
        String error = "😀".repeat(2000);
        SsfOutboxEntry failed = this.store.recordFailure(entry.id(), "t1", this.clock.instant(), error).orElseThrow();
        assertThat(failed.lastError()).hasSizeLessThan(600).endsWith("...");
    }

    @Test
    void payloadIsKeptAsItIs() {
        String payload = "eyJ" + "x".repeat(20000) + ".ä中";
        SsfOutboxEntry entry = this.store
            .enqueue(SsfOutboxEntry.builder(ALICE, "big", "urn:example:event", payload).metadata("{\"a\":1}").build());
        SsfOutboxEntry read = this.store.find(entry.id()).orElseThrow();
        assertThat(read.payload()).isEqualTo(payload);
        assertThat(read.metadata()).isEqualTo("{\"a\":1}");
    }

    @Test
    void payloadThatDoesNotFitItsColumnIsRefusedAndNeverCutOff() {
        // TEXT holds 64 KB on MySQL and MariaDB and anything elsewhere
        String payload = "x".repeat(100_000);
        SsfOutboxEntry entry;
        try {
            entry = this.store.enqueue(SsfOutboxEntry.builder(ALICE, "huge", "urn:example:event", payload).build());
        }
        catch (SsfJdbcException ex) {
            assertThat(this.store.count(ALICE, SsfOutboxStatus.PENDING)).isZero();
            return;
        }
        assertThat(this.store.find(entry.id()).orElseThrow().payload()).isEqualTo(payload);
    }

    @Test
    void statementThatTheDatabaseEndedToBreakADeadlockIsRunAgain() {
        java.util.concurrent.atomic.AtomicInteger deadlocks = new java.util.concurrent.atomic.AtomicInteger(2);
        SsfJdbcOperations real = this.jdbc;
        SsfJdbcOperations flaky = new SsfJdbcOperations() {
            @Override
            public int update(String sql, Object... args) {
                if (sql.contains("STATUS = 'DELIVERED'") && deadlocks.getAndDecrement() > 0) {
                    throw new SsfJdbcException("Deadlock found when trying to get lock", "40001", null);
                }
                return real.update(sql, args);
            }

            @Override
            public <T> List<T> query(String sql, org.easyssf.core.jdbc.SsfJdbcRowMapper<T> mapper, Object... args) {
                return real.query(sql, mapper, args);
            }

            @Override
            public <T> List<T> query(String sql, int maxRows, org.easyssf.core.jdbc.SsfJdbcRowMapper<T> mapper,
                    Object... args) {
                return real.query(sql, maxRows, mapper, args);
            }

            @Override
            public void execute(String sql) {
                real.execute(sql);
            }

            @Override
            public boolean tableExists(String table) {
                return real.tableExists(table);
            }
        };
        SsfOutboxStore store = new JdbcSsfOutboxStore(flaky, SsfJdbcDialect.STANDARD,
                JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX, this.clock);
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        claim("t1", 10);
        // the delivery is recorded all the same, and not left to be pushed again
        assertThat(store.markDelivered(entry.id(), "t1")).isPresent();
        assertThat(deadlocks.get()).isLessThanOrEqualTo(0);
        assertThat(JdbcSsfOutboxStore.isDeadlock(new SsfJdbcException("ORA-00060", "61000", null))).isTrue();
        assertThat(JdbcSsfOutboxStore.isDeadlock(new SsfJdbcException("syntax error", "42000", null))).isFalse();
    }

    @Test
    void claimYieldsAnOwnerAnotherNodeClaimedAnEntryOfAtTheSameTime() {
        SsfOutboxEntry first = enqueue(ALICE, "a1");
        this.clock.advance(Duration.ofSeconds(1));
        SsfOutboxEntry second = enqueue(ALICE, "a2");
        SsfOutboxEntry other = enqueue(BOB, "b1");
        SsfTransmitterJdbcStatements sql = SsfJdbcDialect.of(this.jdbc.databaseProductName())
            .statements(JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX);
        long now = this.clock.instant().toEpochMilli();
        // another node takes the second entry of alice the moment this one has taken
        // its first: what happens when an entry that was put off becomes due between
        // the reads of two claims, so that each saw another oldest entry
        AtomicBoolean raced = new AtomicBoolean();
        SsfJdbcOperations racing = new SsfJdbcOperations() {

            @Override
            public int update(String statement, Object... args) {
                int updated = JdbcSsfOutboxStoreTests.this.jdbc.update(statement, args);
                if (statement.contains("SET CLAIM_TOKEN = ?") && raced.compareAndSet(false, true)) {
                    assertThat(JdbcSsfOutboxStoreTests.this.jdbc.update(sql.outboxClaim(), "elsewhere",
                            now + LEASE.toMillis(), second.id(), SsfOutboxKinds.PUSH, now, now))
                        .isEqualTo(1);
                }
                return updated;
            }

            @Override
            public <T> List<T> query(String statement, SsfJdbcRowMapper<T> mapper, Object... args) {
                return JdbcSsfOutboxStoreTests.this.jdbc.query(statement, mapper, args);
            }

            @Override
            public <T> List<T> query(String statement, int maxRows, SsfJdbcRowMapper<T> mapper, Object... args) {
                return JdbcSsfOutboxStoreTests.this.jdbc.query(statement, maxRows, mapper, args);
            }

            @Override
            public void execute(String statement) {
                JdbcSsfOutboxStoreTests.this.jdbc.execute(statement);
            }

            @Override
            public boolean tableExists(String table) {
                return JdbcSsfOutboxStoreTests.this.jdbc.tableExists(table);
            }

            @Override
            public String databaseProductName() {
                return JdbcSsfOutboxStoreTests.this.jdbc.databaseProductName();
            }

        };
        SsfOutboxStore node = new JdbcSsfOutboxStore(racing, sql, this.clock);

        // the stream of alice is with the other node: this one gives its entry back
        assertThat(node.claimDue(SsfOutboxClaim.heads(SsfOutboxKinds.PUSH, null, "here", LEASE, 10, Set.of())))
            .extracting(SsfOutboxEntry::id)
            .containsExactly(other.id());
        assertThat(raced).isTrue();
        assertThat(this.store.find(first.id()).orElseThrow().claimToken()).isNull();
        assertThat(this.store.find(second.id()).orElseThrow().claimToken()).isEqualTo("elsewhere");
        // and takes it when the other node is done with the stream
        assertThat(this.store.markDelivered(second.id(), "elsewhere")).isPresent();
        this.clock.advance(Duration.ofSeconds(1));
        assertThat(node.claimDue(SsfOutboxClaim.heads(SsfOutboxKinds.PUSH, null, "here", LEASE, 10, Set.of())))
            .extracting(SsfOutboxEntry::id)
            .containsExactly(first.id());
    }

    @Test
    void lockIsOneNodesUntilItIsGivenBackOrRunsOut() {
        SsfTransmitterLock lock = new JdbcSsfTransmitterLock(this.jdbc,
                SsfJdbcDialect.of(this.jdbc.databaseProductName()), JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX,
                this.clock);
        Duration lease = Duration.ofMinutes(5);
        assertThat(lock.tryAcquire("easyssf-outbox:ssf-push", "node-1", lease)).isTrue();
        assertThat(lock.tryAcquire("easyssf-outbox:ssf-push", "node-2", lease)).isFalse();
        // its holder may take it again, and another lock is another lock
        assertThat(lock.tryAcquire("easyssf-outbox:ssf-push", "node-1", lease)).isTrue();
        assertThat(lock.tryAcquire("easyssf-outbox:ssf-poll", "node-2", lease)).isTrue();

        // giving back what one does not hold changes nothing
        lock.release("easyssf-outbox:ssf-push", "node-2");
        assertThat(lock.tryAcquire("easyssf-outbox:ssf-push", "node-2", lease)).isFalse();
        lock.release("easyssf-outbox:ssf-push", "node-1");
        assertThat(lock.tryAcquire("easyssf-outbox:ssf-push", "node-2", lease)).isTrue();

        // a node that died with the lock leaves it when the lease is over
        this.clock.advance(lease.minusSeconds(1));
        assertThat(lock.tryAcquire("easyssf-outbox:ssf-push", "node-1", lease)).isFalse();
        this.clock.advance(Duration.ofSeconds(1));
        assertThat(lock.tryAcquire("easyssf-outbox:ssf-push", "node-1", lease)).isTrue();
    }

    @Test
    void aStalePushClaimCannotStrandAnEntryOnThePollSide() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        SsfOutboxOwner polled = ALICE.withKind(SsfOutboxKinds.POLL);
        var sql = SsfJdbcDialect.of(this.jdbc.databaseProductName())
            .statements(JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX);
        AtomicBoolean switched = new AtomicBoolean();
        var changing = new DataSourceSsfJdbcOperations(database().current()) {
            @Override
            public int update(String statement, Object... args) {
                if (statement.equals(sql.outboxClaim()) && switched.compareAndSet(false, true)) {
                    // Another node changes the stream after selection and before the
                    // claim update.
                    assertThat(store.changeKind(ALICE, SsfOutboxKinds.POLL)).isEqualTo(1);
                }
                return super.update(statement, args);
            }
        };
        var drainer = new JdbcSsfOutboxStore(changing, sql, this.clock);
        drainer.claimDue(new SsfOutboxClaim(SsfOutboxKinds.PUSH, null, "tick", LEASE, 1, 0));
        assertThat(switched).isTrue();
        // The stream switches back before this tick releases its unprocessed entries.
        this.store.changeKind(polled, SsfOutboxKinds.PUSH);
        drainer.releaseClaims(List.of(entry.id()), "tick");
        this.clock.advance(LEASE.plusSeconds(1));
        assertThat(this.store.find(entry.id()).orElseThrow().kind()).isEqualTo(SsfOutboxKinds.PUSH);
        assertThat(claim("next", 1)).extracting(SsfOutboxEntry::correlationId).containsExactly("a1");
    }

    /**
     * The entries that are due are read, and then taken one by one. Between the two
     * another node may have pushed an entry, failed and put it off: it is not due any
     * more, and taking it would push it again at once, against the backoff or what the
     * receiver asked for with Retry-After, and count an attempt early.
     */
    @Test
    void entryAnotherNodePutOffAfterItWasReadIsNotTakenBeforeItIsDue() {
        SsfOutboxEntry entry = enqueue(ALICE, "a1");
        var sql = SsfJdbcDialect.of(this.jdbc.databaseProductName())
            .statements(JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX);
        AtomicBoolean putOff = new AtomicBoolean();
        var interleaved = new DataSourceSsfJdbcOperations(database().current()) {
            @Override
            public int update(String statement, Object... args) {
                if (statement.equals(sql.outboxClaim()) && putOff.compareAndSet(false, true)) {
                    // the other node: takes the entry, fails to push it, and says so
                    assertThat(claim("other", 1)).hasSize(1);
                    assertThat(store.recordFailure(entry.id(), "other", clock.instant().plus(Duration.ofHours(1)),
                            "HTTP 503"))
                        .isPresent();
                }
                return super.update(statement, args);
            }
        };
        var node = new JdbcSsfOutboxStore(interleaved, sql, this.clock);
        assertThat(node.claimDue(new SsfOutboxClaim(SsfOutboxKinds.PUSH, null, "tick", LEASE, 1, 0))).isEmpty();
        assertThat(putOff).isTrue();
        this.clock.advance(Duration.ofMinutes(59));
        assertThat(claim("early", 1)).isEmpty();
        this.clock.advance(Duration.ofMinutes(1));
        assertThat(claim("due", 1)).singleElement().satisfies((due) -> {
            assertThat(due.correlationId()).isEqualTo("a1");
            assertThat(due.attempts()).isEqualTo(1);
        });
    }

}
