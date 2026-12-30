package org.easyssf.receiver.jdbc;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.jdbc.SsfJdbcException;
import org.easyssf.core.jdbc.SsfJdbcMigrator;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcRowMapper;
import org.easyssf.receiver.poll.SsfPendingAck;
import org.easyssf.receiver.set.SsfJtiDedupStore;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * The tests of the JDBC stores, run against H2 by {@link JdbcSsfStoresTests} and against
 * containers by {@link PostgresJdbcSsfStoresTests}, {@link MySqlJdbcSsfStoresTests} and
 * {@link MariaDbJdbcSsfStoresTests}.
 */
abstract class AbstractJdbcSsfStoresTests {

    private static final String ISSUER = "https://idp.example";

    private static final Instant NOW = Instant.parse("2026-10-02T10:00:00Z");

    private static final String PREFIX = JdbcSsfSchema.DEFAULT_TABLE_PREFIX;

    private final MutableClock clock = new MutableClock(NOW);

    private SsfJdbcOperations jdbc;

    /**
     * Returns operations on an empty database: none of the tables of the tests exist.
     */
    protected abstract SsfJdbcOperations emptyDatabase();

    /**
     * Returns the types of a column that keeps 255 characters and takes two different
     * texts for the same: the first without regard to case, as the default collation of
     * MySQL does, the others in what else the database has to offer.
     */
    protected abstract List<String> typesThatCompareInexactly();

    /**
     * Whether a release before 0.10.0 had tables for this database: the tests about
     * tables of such a release are for the others only.
     */
    protected boolean hadTablesBeforeTheSchemaHadVersions() {
        return true;
    }

    private static String schemaThatComparesExactly(String database) {
        return switch (String.valueOf(database)) {
            case "MariaDB" -> "schema-mariadb.sql";
            case "Oracle" -> "schema-oracle.sql";
            case "Microsoft SQL Server" -> "schema-sqlserver.sql";
            default -> "schema-mysql.sql";
        };
    }

    private void assumeTablesOfEarlierReleases() {
        Assumptions.assumeTrue(hadTablesBeforeTheSchemaHadVersions(),
                "no release before 0.10.0 had tables for this database");
    }

    /** an identifier as the stores write it into a column of this database */
    private String stored(String identifier) {
        return JdbcSsfIdentifiers.of(this.jdbc.databaseProductName()).stored(identifier);
    }

    /** the identifier a column of this database keeps */
    private String read(String stored) {
        return JdbcSsfIdentifiers.of(this.jdbc.databaseProductName()).read(stored);
    }

    @BeforeEach
    void createTables() {
        this.jdbc = emptyDatabase();
        String database = this.jdbc.databaseProductName();
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.processedSetTable(PREFIX),
                JdbcSsfSchema.createProcessedSetTable(PREFIX, database), true, null);
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.revocationTable(PREFIX),
                JdbcSsfSchema.createRevocationTable(PREFIX, database), true, null);
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.pollAckTable(PREFIX),
                JdbcSsfSchema.createPollAckTable(PREFIX, database), true, null);
    }

    private JdbcSsfPollAckStore ackStore() {
        JdbcSsfPollAckStore store = new JdbcSsfPollAckStore(this.jdbc, PREFIX);
        store.setRetention(Duration.ofDays(1));
        store.setClock(this.clock);
        return store;
    }

    private JdbcSsfJtiDedupStore dedupStore() {
        JdbcSsfJtiDedupStore store = new JdbcSsfJtiDedupStore(this.jdbc, PREFIX);
        store.setRetention(Duration.ofDays(1));
        store.setClock(this.clock);
        return store;
    }

    private JdbcSsfTokenRevocationStore revocationStore() {
        JdbcSsfTokenRevocationStore store = new JdbcSsfTokenRevocationStore(this.jdbc, PREFIX, Duration.ofMinutes(10));
        store.setClock(this.clock);
        return store;
    }

    @Test
    void prefixThatIsNoNameIsRefusedBeforeAnyStatementIsMade() {
        assertThatIllegalArgumentException().isThrownBy(() -> SsfReceiverJdbcStatements.of("X; DROP TABLE Y"));
    }

    @Test
    void statementHasAPlaceholderForEveryParameterItNames() {
        SsfReceiverJdbcStatements sql = SsfReceiverJdbcStatements.of("APP_");
        assertThat(sql.processedSetInsert()).startsWith("INSERT INTO APP_PROCESSED_SET");
        assertThat(placeholders(sql.processedSetInsert())).isEqualTo(4);
        assertThat(placeholders(sql.processedSetMoveClaim())).isEqualTo(4);
        assertThat(placeholders(sql.processedSetMarkProcessed())).isEqualTo(4);
        assertThat(placeholders(sql.pollAckDelete(3))).isEqualTo(1 + 3);
        assertThat(placeholders(sql.revocationUpdate())).isEqualTo(7);
        assertThat(placeholders(sql.revocationExtend())).isEqualTo(6);
        assertThat(placeholders(sql.revocationSelectRow())).isEqualTo(3);
        assertThat(placeholders(sql.revocationSelect(1))).isEqualTo(2 + 2);
        assertThat(placeholders(sql.revocationSelect(2))).isEqualTo(2 + 4);
    }

    @Test
    void storesRunTheStatementsOfTheInstallation() {
        List<String> ran = new ArrayList<>();
        SsfJdbcOperations real = this.jdbc;
        SsfJdbcOperations recording = new SsfJdbcOperations() {
            @Override
            public int update(String sql, Object... args) {
                ran.add(sql);
                return real.update(sql, args);
            }

            @Override
            public <T> List<T> query(String sql, SsfJdbcRowMapper<T> mapper, Object... args) {
                ran.add(sql);
                return real.query(sql, mapper, args);
            }

            @Override
            public <T> List<T> query(String sql, int maxRows, SsfJdbcRowMapper<T> mapper, Object... args) {
                ran.add(sql);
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

            @Override
            public String databaseProductName() {
                return real.databaseProductName();
            }
        };
        SsfReceiverJdbcStatements statements = new SsfReceiverJdbcStatements() {
            @Override
            public String revocationSelect(int identifiers) {
                return SsfReceiverJdbcStatements.super.revocationSelect(identifiers) + " /* app */";
            }

            @Override
            public String pollAckCount() {
                return SsfReceiverJdbcStatements.super.pollAckCount() + " /* app */";
            }

            @Override
            public String processedSetSelect() {
                return SsfReceiverJdbcStatements.super.processedSetSelect() + " /* app */";
            }
        };
        JdbcSsfTokenRevocationStore revocations = new JdbcSsfTokenRevocationStore(recording, statements,
                Duration.ofMinutes(10));
        revocations.revokeSession(ISSUER, "session-1");
        // the statement of the installation, and it does what the store asked for
        assertThat(revocations.isSessionRevoked(ISSUER, "session-1")).isTrue();
        assertThat(revocations.isSessionRevoked(ISSUER, "session-2")).isFalse();
        assertThat(ran).anyMatch((sql) -> sql.endsWith("(KIND = ? AND ID = ?)) /* app */"));

        JdbcSsfPollAckStore acks = new JdbcSsfPollAckStore(recording, statements);
        acks.record(ISSUER, new SsfPendingAck("jti-1", null, null));
        assertThat(acks.size(ISSUER)).isEqualTo(1);
        assertThat(ran).anyMatch((sql) -> sql.endsWith("WHERE ISSUER = ? /* app */"));

        JdbcSsfJtiDedupStore dedup = new JdbcSsfJtiDedupStore(recording, statements);
        SsfEventToken set = new SsfEventToken("jti-1", ISSUER, NOW, List.of(), Map.of(), null, null, Map.of());
        assertThat(dedup.claim(set).isNew()).isTrue();
        // the second delivery is told by the insert that is refused, and then looked up
        assertThat(dedup.claim(set).isNew()).isFalse();
        assertThat(ran).anyMatch((sql) -> sql.endsWith("WHERE ISSUER = ? AND JTI = ? /* app */"));
    }

    private static int placeholders(String sql) {
        return (int) sql.chars().filter((character) -> character == '?').count();
    }

    @Test
    void schemaFileMatchesTheStatementsThatCreateTheTables() throws Exception {
        String schema = new String(getClass().getResourceAsStream("schema.sql").readAllBytes(), StandardCharsets.UTF_8);
        List<String> statements = Arrays.stream(schema.replaceAll("(?m)^--.*$", "").split(";"))
            .map(AbstractJdbcSsfStoresTests::normalize)
            .filter((statement) -> !statement.isEmpty())
            .toList();
        List<String> expected = new ArrayList<>(JdbcSsfSchema.createProcessedSetTable(PREFIX));
        expected.addAll(JdbcSsfSchema.createRevocationTable(PREFIX));
        expected.addAll(JdbcSsfSchema.createPollAckTable(PREFIX));
        assertThat(statements).isEqualTo(expected.stream().map(AbstractJdbcSsfStoresTests::normalize).toList());
    }

    /**
     * Oracle Database and Microsoft SQL Server have types of their own: the scripts for
     * them are the statements the library makes for them, in the migration and in the
     * schema an installation creates by hand.
     */
    @Test
    void scriptsForOracleAndSqlServerAreTheStatementsMadeForThem() throws Exception {
        for (Map.Entry<String, String> database : Map
            .of("Oracle", "schema-oracle.sql", "Microsoft SQL Server", "schema-sqlserver.sql")
            .entrySet()) {
            String product = database.getKey();
            List<String> expected = new ArrayList<>(JdbcSsfSchema.createProcessedSetTable(PREFIX, product));
            expected.addAll(JdbcSsfSchema.createRevocationTable(PREFIX, product));
            expected.addAll(JdbcSsfSchema.createPollAckTable(PREFIX, product));
            List<String> normalized = expected.stream().map(AbstractJdbcSsfStoresTests::normalize).toList();
            String schema = new String(getClass().getResourceAsStream(database.getValue()).readAllBytes(),
                    StandardCharsets.UTF_8);
            assertThat(Arrays.stream(schema.replaceAll("(?m)^--.*$", "").split(";"))
                .map(AbstractJdbcSsfStoresTests::normalize)
                .filter((statement) -> !statement.isEmpty())).as(database.getValue())
                .containsExactlyElementsOf(normalized);
            List<SsfJdbcMigrator.Migration> migrations = JdbcSsfSchema.migrations(PREFIX, product);
            assertThat(migrations.get(0).statements().stream().map(AbstractJdbcSsfStoresTests::normalize)).as(product)
                .containsExactlyElementsOf(normalized);
            // identifiers are exact from the first version on
            assertThat(migrations.get(1).statements()).as(product).isEmpty();
            assertThat(JdbcSsfSchema.schemaLocation(product)).endsWith(database.getValue());
        }
        assertThat(JdbcSsfSchema.createProcessedSetTable(PREFIX, "Oracle").get(0)).contains("VARCHAR2(255 CHAR)")
            .contains("NUMBER(19)")
            .doesNotContain("BIGINT");
        assertThat(JdbcSsfSchema.createRevocationTable(PREFIX, "Microsoft SQL Server").get(0))
            .contains("ID NVARCHAR(256) COLLATE Latin1_General_100_BIN2 NOT NULL")
            .contains("KIND NVARCHAR(16) NOT NULL")
            .contains("PRIMARY KEY NONCLUSTERED");
        assertThat(JdbcSsfSchema.schemaLocation("PostgreSQL")).isEqualTo(JdbcSsfSchema.SCHEMA_LOCATION);
    }

    /**
     * A {@code jti} is compared as it is (RFC 7519, section 4.1.7): two that differ in
     * case or in trailing spaces are two SETs, on every database. Microsoft SQL Server
     * compares text without its trailing spaces, which the stores work around.
     */
    @Test
    void setsWhoseJtiDifferInCaseOrTrailingSpacesAreDifferentSets() {
        JdbcSsfJtiDedupStore dedup = dedupStore();
        for (String jti : List.of("jti-a", "jti-a ", "jti-a  ", "JTI-A", " jti-a")) {
            assertThat(dedup.claim(set(jti)).isNew()).as("'" + jti + "'").isTrue();
        }
        assertThat(dedup.claim(set("jti-a ")).isNew()).isFalse();
        JdbcSsfPollAckStore acks = ackStore();
        acks.record(ISSUER, new SsfPendingAck("jti-a", null, null));
        acks.record(ISSUER, new SsfPendingAck("jti-a ", null, null));
        // read back as they were given
        assertThat(acks.pending(ISSUER, 10)).extracting(SsfPendingAck::jti)
            .containsExactlyInAnyOrder("jti-a", "jti-a ");
        acks.remove(ISSUER, List.of("jti-a "));
        assertThat(acks.pending(ISSUER, 10)).extracting(SsfPendingAck::jti).containsExactly("jti-a");
        JdbcSsfTokenRevocationStore revocations = revocationStore();
        revocations.revokeSession(ISSUER, "session-1 ");
        assertThat(revocations.isSessionRevoked(ISSUER, "session-1 ")).isTrue();
        assertThat(revocations.isSessionRevoked(ISSUER, "session-1")).isFalse();
    }

    @Test
    void migrationsAreReadFromTheNumberedScriptsAndAreWhatTheStoresCreate() {
        List<SsfJdbcMigrator.Migration> onAny = JdbcSsfSchema.migrations(PREFIX, "PostgreSQL");
        assertThat(onAny).extracting(SsfJdbcMigrator.Migration::version).containsExactly(1, 2);
        assertThat(onAny).extracting(SsfJdbcMigrator.Migration::description)
            .containsExactly("baseline", "exact identifiers");
        // the baseline is the tables as the stores create them
        List<String> tables = new ArrayList<>(JdbcSsfSchema.createProcessedSetTable(PREFIX));
        tables.addAll(JdbcSsfSchema.createRevocationTable(PREFIX));
        tables.addAll(JdbcSsfSchema.createPollAckTable(PREFIX));
        assertThat(onAny.get(0).statements().stream().map(AbstractJdbcSsfStoresTests::normalize))
            .containsExactlyElementsOf(tables.stream().map(AbstractJdbcSsfStoresTests::normalize).toList());
        // nothing to run where identifiers are compared exactly by default
        assertThat(onAny.get(1).statements()).isEmpty();
        for (String database : List.of("MySQL", "MariaDB")) {
            SsfJdbcMigrator.Migration exact = JdbcSsfSchema.migrations(PREFIX, database).get(1);
            List<String> statements = new ArrayList<>();
            for (String table : List.of(JdbcSsfSchema.processedSetTable(PREFIX), JdbcSsfSchema.revocationTable(PREFIX),
                    JdbcSsfSchema.pollAckTable(PREFIX))) {
                statements.addAll(JdbcSsfSchema.exactIdentifierStatements(table, database));
            }
            assertThat(exact.statements().stream().map(AbstractJdbcSsfStoresTests::normalize)).as(database)
                .containsExactlyElementsOf(statements.stream().map(AbstractJdbcSsfStoresTests::normalize).toList());
            // it rebuilds the tables: the nodes that wait for it wait longer
            assertThat(exact.patience()).as(database).isEqualTo(Duration.ofMinutes(30));
        }
        // and with the prefix of the installation
        assertThat(JdbcSsfSchema.migrations("MY_", "MySQL"))
            .allSatisfy((migration) -> assertThat(migration.statements()).isNotEmpty()
                .allSatisfy((statement) -> assertThat(statement).contains("MY_").doesNotContain("EASYSSF_")));
    }

    /**
     * The stores work on the tables, which on MySQL and MariaDB says that identifiers are
     * compared exactly: a store refuses a table that does not.
     */
    private void assertStoresWork(SsfJdbcOperations database) {
        assertThat(new JdbcSsfJtiDedupStore(database, PREFIX).claim(set("jti-1")).isNew()).isTrue();
        JdbcSsfPollAckStore acks = new JdbcSsfPollAckStore(database, PREFIX);
        acks.record(ISSUER, SsfPendingAck.ack("jti-1"));
        assertThat(acks.size(ISSUER)).isEqualTo(1);
        new JdbcSsfTokenRevocationStore(database, PREFIX, Duration.ofMinutes(1)).revokeSession(ISSUER, "s");
    }

    private static SsfJdbcMigrator versions(SsfJdbcOperations database) {
        return new SsfJdbcMigrator(database, JdbcSsfSchema.schemaVersionTable(PREFIX), JdbcSsfSchema.COMPONENT);
    }

    @Test
    void newDatabaseIsBroughtToTheSchemaOfTheReleaseByItsMigrations() {
        SsfJdbcOperations fresh = emptyDatabase();
        assertThat(JdbcSsfSchema.mismatch(fresh, PREFIX)).isNull();
        assertThat(JdbcSsfSchema.migrate(fresh, PREFIX)).extracting(SsfJdbcMigrator.Migration::version)
            .containsExactly(1, 2);
        assertThat(versions(fresh).version()).hasValue(2);
        assertThat(JdbcSsfSchema.mismatch(fresh, PREFIX)).isNull();
        assertStoresWork(fresh);
        // and every later start finds nothing to do
        assertThat(JdbcSsfSchema.migrate(fresh, PREFIX)).isEmpty();
    }

    /**
     * Two nodes start on a new database. The second looks at the version table before the
     * first has noted anything there, and goes on when the first has created its first
     * table: it must not take that table for one of a release before the schema had
     * versions and create the others, as the first node then fails on them and leaves its
     * migration started and never finished.
     */
    @Test
    void nodeThatStartsWhileAnotherCreatesTheTablesWaitsForIt() throws Exception {
        SsfJdbcOperations fresh = emptyDatabase();
        // makes the version table, so that both nodes read it and neither creates it
        versions(fresh).baseline(List.of());
        CountDownLatch secondLooked = new CountDownLatch(1);
        CountDownLatch firstCreatedATable = new CountDownLatch(1);
        AtomicInteger callsOfTheSecond = new AtomicInteger();
        AtomicBoolean secondDone = new AtomicBoolean();
        SsfJdbcOperations first = intercepted(fresh, (method, phase) -> {
            if (method.equals("execute") && phase.equals("after") && firstCreatedATable.getCount() > 0) {
                firstCreatedATable.countDown();
                // gives the second node the time to do what it does with that table
                int seen = callsOfTheSecond.get();
                long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                while (!secondDone.get() && callsOfTheSecond.get() < seen + 3 && System.nanoTime() < deadline) {
                    Thread.onSpinWait();
                }
            }
        });
        SsfJdbcOperations second = intercepted(fresh, (method, phase) -> {
            if (!phase.equals("after")) {
                return;
            }
            callsOfTheSecond.incrementAndGet();
            if (method.equals("query") && secondLooked.getCount() > 0) {
                // it has read the versions and found none: now the first node starts
                secondLooked.countDown();
                await(firstCreatedATable);
            }
        });
        ExecutorService nodes = Executors.newFixedThreadPool(2);
        try {
            Future<?> secondNode = nodes.submit(() -> {
                try {
                    return JdbcSsfSchema.migrate(second, PREFIX);
                }
                finally {
                    secondDone.set(true);
                }
            });
            await(secondLooked);
            Future<?> firstNode = nodes.submit(() -> JdbcSsfSchema.migrate(first, PREFIX));
            firstNode.get(30, TimeUnit.SECONDS);
            secondNode.get(30, TimeUnit.SECONDS);
        }
        finally {
            nodes.shutdownNow();
        }
        assertThat(JdbcSsfSchema.mismatch(fresh, PREFIX)).isNull();
        assertThat(versions(fresh).version()).hasValue(2);
        assertStoresWork(fresh);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    /**
     * The database as a node sees it, with a listener that is told of every call, before
     * and after it.
     */
    private static SsfJdbcOperations intercepted(SsfJdbcOperations database, BiConsumer<String, String> listener) {
        return (SsfJdbcOperations) Proxy.newProxyInstance(SsfJdbcOperations.class.getClassLoader(),
                new Class<?>[] { SsfJdbcOperations.class }, (proxy, method, arguments) -> {
                    listener.accept(method.getName(), "before");
                    try {
                        return method.invoke(database, arguments);
                    }
                    catch (InvocationTargetException ex) {
                        throw ex.getCause();
                    }
                    finally {
                        listener.accept(method.getName(), "after");
                    }
                });
    }

    /**
     * A prefix that names a schema, {@code SSFQ.EASYSSF_}: the tables are in that schema,
     * and a constraint and an index are not named with it, which PostgreSQL refuses.
     */
    @Test
    void tablesAreCreatedInTheSchemaAPrefixNames() {
        SsfJdbcOperations fresh = emptyDatabase();
        try {
            fresh.execute("DROP SCHEMA IF EXISTS SSFQ CASCADE");
        }
        catch (SsfJdbcException ex) {
            // MySQL and MariaDB have no CASCADE there, and no schema to drop on a first
            // run
        }
        try {
            fresh.execute("CREATE SCHEMA SSFQ");
        }
        catch (SsfJdbcException ex) {
            Assumptions.abort("the user of this database may not create a schema: " + ex.getMessage());
        }
        String prefix = "SSFQ." + PREFIX;
        assertThat(JdbcSsfSchema.migrate(fresh, prefix)).extracting(SsfJdbcMigrator.Migration::version)
            .containsExactly(1, 2);
        assertThat(JdbcSsfSchema.mismatch(fresh, prefix)).isNull();
        assertThat(fresh.tableExists("SSFQ." + JdbcSsfSchema.processedSetTable(PREFIX))).isTrue();
        // and none outside of it
        assertThat(fresh.tableExists(JdbcSsfSchema.processedSetTable(PREFIX))).isFalse();
        assertThat(new JdbcSsfJtiDedupStore(fresh, prefix).claim(set("jti-1")).isNew()).isTrue();
        JdbcSsfPollAckStore acks = new JdbcSsfPollAckStore(fresh, prefix);
        acks.record(ISSUER, SsfPendingAck.ack("jti-1"));
        assertThat(acks.size(ISSUER)).isEqualTo(1);
        new JdbcSsfTokenRevocationStore(fresh, prefix, Duration.ofMinutes(1)).revokeSession(ISSUER, "s");
        assertThat(JdbcSsfSchema.migrate(fresh, prefix)).isEmpty();
    }

    @Test
    void missingTablesUseTheTypesOfTheDatabaseWhenAdoptingAPartialSchema() {
        SsfJdbcOperations partial = emptyDatabase();
        JdbcSsfSchema.createProcessedSetTable(PREFIX, partial.databaseProductName()).forEach(partial::execute);
        JdbcSsfSchema.migrate(partial, PREFIX);
        assertStoresWork(partial);
    }

    @Test
    void tablesOfRelease0dot9dot0AreTakenForTheBaselineAndMigratedFromThere() {
        assumeTablesOfEarlierReleases();
        SsfJdbcOperations old = emptyDatabase();
        // as 0.9.0 created them: nothing said about how identifiers are compared
        JdbcSsfSchema.createProcessedSetTable(PREFIX).forEach(old::execute);
        JdbcSsfSchema.createRevocationTable(PREFIX).forEach(old::execute);
        JdbcSsfSchema.createPollAckTable(PREFIX).forEach(old::execute);
        old.update(
                "INSERT INTO " + JdbcSsfSchema.processedSetTable(PREFIX)
                        + " (ISSUER, JTI, STATE, STATE_CHANGED_AT) VALUES (?, ?, ?, ?)",
                ISSUER, "kept", "PROCESSED", System.currentTimeMillis());

        // the baseline is noted, not run: creating the tables again would fail
        assertThat(JdbcSsfSchema.migrate(old, PREFIX)).extracting(SsfJdbcMigrator.Migration::version)
            .containsExactly(2);
        assertThat(versions(old).version()).hasValue(2);
        assertStoresWork(old);
        // with the rows it had
        assertThat(old.query("SELECT COUNT(*) FROM " + JdbcSsfSchema.processedSetTable(PREFIX), (row) -> row.getInt(1)))
            .containsExactly(2);
    }

    @Test
    void tablesOfTheFirstReleaseAreBroughtToTheBaselineFirst() throws Exception {
        assumeTablesOfEarlierReleases();
        SsfJdbcOperations first = emptyDatabase();
        // 0.1.0: no state of a SET, and no table of acknowledgements
        statements("migration/V0_1_0__processed_sets_and_revocations.sql").forEach(first::execute);
        assertThat(first.tableExists(JdbcSsfSchema.pollAckTable(PREFIX))).isFalse();

        assertThat(JdbcSsfSchema.migrate(first, PREFIX)).extracting(SsfJdbcMigrator.Migration::version)
            .containsExactly(2);
        assertThat(JdbcSsfSchema.missingUpgrades(first, JdbcSsfSchema.processedSetTable(PREFIX),
                JdbcSsfSchema.processedSetUpgrades(PREFIX)))
            .isEmpty();
        assertStoresWork(first);
    }

    @Test
    void receiverAppliesItsOwnMigrationsAndLeavesTheOnesOfATransmitterAlone() {
        SsfJdbcOperations shared = emptyDatabase();
        // a transmitter in the same database, under the same prefix, with a migration of
        // its own that is at version 3 and one that failed
        SsfJdbcMigrator transmitter = new SsfJdbcMigrator(shared, JdbcSsfSchema.schemaVersionTable(PREFIX),
                SsfJdbcMigrator.TRANSMITTER);
        assertThatThrownBy(() -> transmitter.migrate(List.of(new SsfJdbcMigrator.Migration(1, "one", List.of()),
                new SsfJdbcMigrator.Migration(2, "two", List.of()),
                new SsfJdbcMigrator.Migration(3, "three", List.of()),
                new SsfJdbcMigrator.Migration(4, "broken",
                        List.of("ALTER TABLE NO_SUCH_TABLE_OF_OURS ADD X INTEGER")))))
            .isInstanceOf(SsfJdbcException.class);

        // the receiver starts at its own version 1, and is not held up
        assertThat(JdbcSsfSchema.migrate(shared, PREFIX)).extracting(SsfJdbcMigrator.Migration::version)
            .containsExactly(1, 2);
        assertThat(versions(shared).version()).hasValue(2);
        assertThat(transmitter.version()).hasValue(3);
        assertThat(JdbcSsfSchema.mismatch(shared, PREFIX)).isNull();
        assertStoresWork(shared);
    }

    @Test
    void migrationScriptsLeadToTheCurrentSchema() throws Exception {
        assumeTablesOfEarlierReleases();
        SsfJdbcOperations fresh = emptyDatabase();
        for (String script : List.of("migration/V0_1_0__processed_sets_and_revocations.sql",
                "migration/V0_3_0__dedup_state_and_poll_acks.sql", "migration/V0_4_0__state_changed_at.sql")) {
            statements(script).forEach(fresh::execute);
        }
        // what MySQL and MariaDB need on top, schema-mysql.sql and schema-mariadb.sql
        for (String table : List.of(JdbcSsfSchema.processedSetTable(PREFIX), JdbcSsfSchema.revocationTable(PREFIX),
                JdbcSsfSchema.pollAckTable(PREFIX))) {
            JdbcSsfSchema.exactIdentifierStatements(table, fresh.databaseProductName()).forEach(fresh::execute);
        }
        // every table has every column of this release: nothing to create or upgrade
        JdbcSsfSchema.prepareTable(fresh, JdbcSsfSchema.processedSetTable(PREFIX),
                JdbcSsfSchema.createProcessedSetTable(PREFIX), JdbcSsfSchema.processedSetUpgrades(PREFIX), false, null);
        JdbcSsfSchema.prepareTable(fresh, JdbcSsfSchema.revocationTable(PREFIX),
                JdbcSsfSchema.createRevocationTable(PREFIX), false, null);
        JdbcSsfSchema.prepareTable(fresh, JdbcSsfSchema.pollAckTable(PREFIX), JdbcSsfSchema.createPollAckTable(PREFIX),
                false, null);
        assertThat(new JdbcSsfJtiDedupStore(fresh, PREFIX).claim(set("jti-1")).isNew()).isTrue();
        JdbcSsfPollAckStore acks = new JdbcSsfPollAckStore(fresh, PREFIX);
        acks.record(ISSUER, SsfPendingAck.ack("jti-1"));
        assertThat(acks.size(ISSUER)).isEqualTo(1);
        new JdbcSsfTokenRevocationStore(fresh, PREFIX, Duration.ofMinutes(1)).revokeSession(ISSUER, "s");
    }

    @Test
    void missingColumnsAreAddedWhereTablesMayBeCreatedAndReportedOtherwise() {
        assumeTablesOfEarlierReleases();
        this.jdbc.execute("DROP TABLE EASYSSF_PROCESSED_SET");
        statements("migration/V0_1_0__processed_sets_and_revocations.sql").stream()
            .filter((statement) -> statement.contains("EASYSSF_PROCESSED_SET"))
            .forEach(this.jdbc::execute);
        List<JdbcSsfSchema.Upgrade> upgrades = JdbcSsfSchema.processedSetUpgrades(PREFIX);

        assertThatIllegalStateException()
            .isThrownBy(() -> JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.processedSetTable(PREFIX),
                    JdbcSsfSchema.createProcessedSetTable(PREFIX), upgrades, false, "or else"))
            .withMessageContaining("[STATE, STATE_CHANGED_AT]")
            .withMessageContaining("ALTER TABLE EASYSSF_PROCESSED_SET ADD STATE")
            .withMessageContaining("ALTER TABLE EASYSSF_PROCESSED_SET RENAME COLUMN PROCESSED_AT TO STATE_CHANGED_AT")
            .withMessageContaining("migration/")
            .withMessageContaining("or else");

        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.processedSetTable(PREFIX),
                JdbcSsfSchema.createProcessedSetTable(PREFIX), upgrades, true, null);
        // repeatable
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.processedSetTable(PREFIX),
                JdbcSsfSchema.createProcessedSetTable(PREFIX), upgrades, true, null);
        migrateIdentifiers("EASYSSF_PROCESSED_SET");
        assertThat(dedupStore().claim(set("jti-1")).isNew()).isTrue();
        // the index moved with the column: the retention purge still uses it
        assertThat(this.jdbc.query("SELECT STATE_CHANGED_AT FROM EASYSSF_PROCESSED_SET", (row) -> row.getLong(1)))
            .hasSize(1);
    }

    @Test
    void tableOf0dot3dot0IsUpgradedByRenamingTheColumn() {
        assumeTablesOfEarlierReleases();
        this.jdbc.execute("DROP TABLE EASYSSF_PROCESSED_SET");
        for (String script : List.of("migration/V0_1_0__processed_sets_and_revocations.sql",
                "migration/V0_3_0__dedup_state_and_poll_acks.sql")) {
            statements(script).stream()
                .filter((statement) -> statement.contains("EASYSSF_PROCESSED_SET"))
                .forEach(this.jdbc::execute);
        }
        // a row of the old release keeps its timestamp under the new name (and within the
        // retention)
        long processedAt = NOW.minusSeconds(60).toEpochMilli();
        this.jdbc.update("INSERT INTO EASYSSF_PROCESSED_SET (ISSUER, JTI, STATE, PROCESSED_AT) VALUES (?, ?, ?, ?)",
                ISSUER, "old", "PROCESSED", processedAt);
        assertThatIllegalStateException().isThrownBy(() -> new JdbcSsfJtiDedupStore(this.jdbc, PREFIX))
            .withMessageContaining("[STATE_CHANGED_AT]")
            .withMessageContaining("RENAME COLUMN PROCESSED_AT TO STATE_CHANGED_AT");
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.processedSetTable(PREFIX),
                JdbcSsfSchema.createProcessedSetTable(PREFIX), JdbcSsfSchema.processedSetUpgrades(PREFIX), true, null);
        assertThat(this.jdbc.query("SELECT STATE_CHANGED_AT FROM EASYSSF_PROCESSED_SET WHERE JTI = ?",
                (row) -> row.getLong(1), "old"))
            .containsExactly(processedAt);
        migrateIdentifiers("EASYSSF_PROCESSED_SET");
        assertThat(dedupStore().claim(set("old"))).isEqualTo(SsfJtiDedupStore.Claim.processed());
    }

    @Test
    void schemaFilesForMySqlAndMariaDbMatchTheStatementsThatMakeThemCompareIdentifiersExactly() {
        List<String> tables = List.of(JdbcSsfSchema.processedSetTable(PREFIX), JdbcSsfSchema.revocationTable(PREFIX),
                JdbcSsfSchema.pollAckTable(PREFIX));
        for (Map.Entry<String, String> database : Map.of("MySQL", "schema-mysql.sql", "MariaDB", "schema-mariadb.sql")
            .entrySet()) {
            List<String> expected = tables.stream()
                .flatMap((table) -> JdbcSsfSchema.exactIdentifierStatements(table, database.getKey()).stream())
                .toList();
            assertThat(statements(database.getValue())).as(database.getKey()).isEqualTo(expected).hasSize(3);
        }
        assertThat(statements("schema-mysql.sql")).allMatch((statement) -> statement.contains("utf8mb4_0900_bin"));
        assertThat(statements("schema-mariadb.sql")).allMatch((statement) -> statement.contains("utf8mb4_nopad_bin"));
        assertThat(JdbcSsfSchema.exactIdentifierStatements(tables.get(0), "PostgreSQL")).isEmpty();
        assertThat(JdbcSsfSchema.exactIdentifierStatements(tables.get(0), null)).isEmpty();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> JdbcSsfSchema.exactIdentifierStatements("SOME_TABLE", "MySQL"));
    }

    @Test
    void setsWhoseIdentifiersDifferOnlyInCaseOrAccentsAreDifferentSets() {
        JdbcSsfJtiDedupStore store = dedupStore();
        // RFC 7519, section 4.1.7: a jti is a case-sensitive string
        assertThat(store.claim(set("order-A")).isNew()).isTrue();
        assertThat(store.claim(set("order-a")).isNew()).isTrue();
        assertThat(store.claim(set("ord\u00e9r-a")).isNew()).isTrue();
        assertThat(store.claim(set("https://IDP.example", "order-A")).isNew()).isTrue();
        assertThat(count("EASYSSF_PROCESSED_SET")).isEqualTo(4);
        assertThat(store.claim(set("order-a")).isNew()).isFalse();
    }

    @Test
    void acknowledgementsWhoseIdentifiersDifferOnlyInCaseAreKeptAndRemovedApart() {
        JdbcSsfPollAckStore store = ackStore();
        store.record(ISSUER, SsfPendingAck.ack("order-A"));
        store.record(ISSUER, SsfPendingAck.ack("order-a"));
        store.record("https://IDP.example", SsfPendingAck.ack("order-A"));
        assertThat(store.pending(ISSUER, 10)).extracting(SsfPendingAck::jti)
            .containsExactlyInAnyOrder("order-A", "order-a");
        store.remove(ISSUER, List.of("order-A"));
        assertThat(store.pending(ISSUER, 10)).extracting(SsfPendingAck::jti).containsExactly("order-a");
        assertThat(store.size("https://IDP.example")).isEqualTo(1);
    }

    @Test
    void revocationOfASessionDoesNotRevokeOneWhoseIdDiffersOnlyInCase() {
        JdbcSsfTokenRevocationStore store = revocationStore();
        store.revokeSession(ISSUER, "session-A");
        store.revokeSubject(ISSUER, "Alice", NOW);
        assertThat(store.isSessionRevoked(ISSUER, "session-A")).isTrue();
        assertThat(store.isSessionRevoked(ISSUER, "session-a")).isFalse();
        assertThat(store.isSessionRevoked("https://IDP.example", "session-A")).isFalse();
        assertThat(store.getSubjectRevokedAt(ISSUER, "alice")).isNull();
        assertThat(store.getSubjectRevokedAt(ISSUER, "Alice")).isEqualTo(NOW);
    }

    private void migrateIdentifiers(String table) {
        JdbcSsfSchema.exactIdentifierStatements(table, this.jdbc.databaseProductName()).forEach(this.jdbc::execute);
    }

    @Test
    void existingTablesRequireExplicitCollationChanges() {
        record Table(
                String name,
                List<String> create,
                Runnable store
        ) {
        }
        List<Table> tables = List.of(new Table(JdbcSsfSchema.processedSetTable(PREFIX),
                JdbcSsfSchema.createProcessedSetTable(PREFIX, this.jdbc.databaseProductName()), this::dedupStore),
                new Table(JdbcSsfSchema.revocationTable(PREFIX),
                        JdbcSsfSchema.createRevocationTable(PREFIX, this.jdbc.databaseProductName()),
                        this::revocationStore),
                new Table(JdbcSsfSchema.pollAckTable(PREFIX),
                        JdbcSsfSchema.createPollAckTable(PREFIX, this.jdbc.databaseProductName()), this::ackStore));
        String database = this.jdbc.databaseProductName();
        boolean changeable = "MySQL".equals(database) || "MariaDB".equals(database);
        // a database that has none in the configuration it comes with has nothing to tell
        Assumptions.assumeFalse(typesThatCompareInexactly().isEmpty(),
                "this database has no type that compares inexactly");
        for (String type : typesThatCompareInexactly()) {
            for (Table table : tables) {
                String name = table.name() + " as " + type;
                assertThat(JdbcSsfSchema.comparesIdentifiersExactly(this.jdbc, table.name())).as(name).isTrue();
                this.jdbc.execute("DROP TABLE " + table.name());
                // the table as a database with such a collation creates it
                table.create()
                    .stream()
                    .map((statement) -> statement.replaceAll(
                            "(ISSUER|JTI|ID) N?VARCHAR2?\\([^)]*\\)( COLLATE \\w+)? NOT NULL",
                            "$1 " + type + " NOT NULL"))
                    .forEach(this.jdbc::execute);
                // Even with creation enabled, startup must not rebuild an existing table.
                JdbcSsfSchema.prepareTable(this.jdbc, table.name(), table.create(), true, null);
                assertThatThrownBy(table.store()::run).as(name)
                    .isInstanceOfAny(IllegalStateException.class, SsfJdbcException.class)
                    .hasMessageContaining(table.name())
                    .hasMessageContaining(schemaThatComparesExactly(database))
                    // the statements as they are run, not as a list is printed
                    .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("[ALTER"));
                assertThat(count(table.name())).isZero();
                if (changeable) {
                    migrateIdentifiers(table.name());
                    assertThat(JdbcSsfSchema.comparesIdentifiersExactly(this.jdbc, table.name())).as(name).isTrue();
                    table.store().run();
                }
                else {
                    this.jdbc.execute("DROP TABLE " + table.name());
                    JdbcSsfSchema.prepareTable(this.jdbc, table.name(), table.create(), true, null);
                }
            }
        }
    }

    @Test
    void probeThatFailsForAnotherReasonThanItsCharactersDoesNotPassForATableToChange() {
        String table = JdbcSsfSchema.pollAckTable(PREFIX);
        for (String failing : List.of("INSERT", " IN (")) {
            SsfJdbcOperations timingOut = new SsfJdbcOperations() {

                @Override
                public int update(String sql, Object... args) {
                    fail(sql);
                    return AbstractJdbcSsfStoresTests.this.jdbc.update(sql, args);
                }

                @Override
                public <T> List<T> query(String sql, SsfJdbcRowMapper<T> mapper, Object... args) {
                    fail(sql);
                    return AbstractJdbcSsfStoresTests.this.jdbc.query(sql, mapper, args);
                }

                @Override
                public void execute(String sql) {
                    throw new AssertionError("The table must not be changed: " + sql);
                }

                @Override
                public boolean tableExists(String name) {
                    return AbstractJdbcSsfStoresTests.this.jdbc.tableExists(name);
                }

                @Override
                public String databaseProductName() {
                    return "MySQL";
                }

                private void fail(String sql) {
                    if (sql.contains(failing)) {
                        throw new SsfJdbcException("Could not run " + sql, "HYT00",
                                new java.sql.SQLTimeoutException("Query timed out", "HYT00", 1317));
                    }
                }

            };
            JdbcSsfSchema.prepareTable(timingOut, table, JdbcSsfSchema.createPollAckTable(PREFIX), true, null);
            assertThatExceptionOfType(SsfJdbcException.class).as(failing)
                .isThrownBy(() -> JdbcSsfSchema.requireExactIdentifiers(timingOut, table))
                .withCauseInstanceOf(SsfJdbcException.class)
                .withRootCauseInstanceOf(java.sql.SQLTimeoutException.class);
            // the probe leaves no row behind
            assertThat(count(table)).isZero();
        }
    }

    @Test
    void identifiersOutsideOfTheBasicMultilingualPlaneAreKept() {
        // "one" and U+1F600, which utf8mb3 of MySQL and MariaDB does not keep
        String jti = "one\uD83D\uDE00";
        assertThat(dedupStore().claim(set(jti)).isNew()).isTrue();
        assertThat(dedupStore().claim(set(jti)).isNew()).isFalse();
        ackStore().record(ISSUER, SsfPendingAck.ack(jti));
        assertThat(ackStore().pending(ISSUER, 10)).extracting(SsfPendingAck::jti).containsExactly(jti);
        revocationStore().revokeSession(ISSUER, jti);
        assertThat(revocationStore().isSessionRevoked(ISSUER, jti)).isTrue();
    }

    @Test
    void identifiersThatDifferInATrailingSpaceOrInTheWayAnAccentIsWrittenAreDifferentOnes() {
        JdbcSsfJtiDedupStore dedup = dedupStore();
        // a jti is compared as it is, code point for code point (RFC 7519, section
        // 4.1.7, and section 7.1 on comparing strings: no Unicode Normalization)
        assertThat(dedup.claim(set("order-X")).isNew()).isTrue();
        assertThat(dedup.claim(set("order-X ")).isNew()).isTrue();
        assertThat(dedup.claim(set("caf\u00e9")).isNew()).isTrue();
        assertThat(dedup.claim(set("cafe\u0301")).isNew()).isTrue();
        assertThat(dedup.claim(set("ca\u200Bf\u00e9")).isNew()).isTrue();
        assertThat(dedup.claim(set(ISSUER + " ", "order-X")).isNew()).isTrue();
        assertThat(count("EASYSSF_PROCESSED_SET")).isEqualTo(6);
        assertThat(dedup.claim(set("order-X ")).isNew()).isFalse();

        JdbcSsfPollAckStore acks = ackStore();
        acks.record(ISSUER, SsfPendingAck.ack("order-X"));
        acks.record(ISSUER, SsfPendingAck.ack("order-X "));
        acks.record(ISSUER, SsfPendingAck.ack("caf\u00e9"));
        acks.record(ISSUER, SsfPendingAck.ack("cafe\u0301"));
        acks.remove(ISSUER, List.of("order-X", "caf\u00e9"));
        assertThat(acks.pending(ISSUER, 10)).extracting(SsfPendingAck::jti)
            .containsExactlyInAnyOrder("order-X ", "cafe\u0301");

        JdbcSsfTokenRevocationStore revocations = revocationStore();
        revocations.revokeSession(ISSUER, "session-X");
        revocations.revokeSession(ISSUER, "caf\u00e9");
        assertThat(revocations.isSessionRevoked(ISSUER, "session-X ")).isFalse();
        assertThat(revocations.isSessionRevoked(ISSUER, "cafe\u0301")).isFalse();
        assertThat(revocations.isSessionRevoked(ISSUER, "caf\u00e9")).isTrue();
    }

    @Test
    void errorDescriptionADatabaseDoesNotKeepIsStoredWithTheCharactersReplaced() {
        JdbcSsfPollAckStore store = ackStore();
        // U+0000, which PostgreSQL takes in no text column, and a description cut in the
        // middle of a surrogate pair
        store.record(ISSUER, SsfPendingAck.error("jti-1", "invalid_request", "The SET has the jti 'a\u0000b'"));
        store.record(ISSUER, SsfPendingAck.error("jti-2", "invalid_request", "x".repeat(1023) + "\uD83D\uDE00"));
        store.record(ISSUER, SsfPendingAck.error("jti-3", "invalid_request", "half \uD83D of a pair"));
        assertThat(store.pending(ISSUER, 10)).extracting(SsfPendingAck::jti, SsfPendingAck::errorDescription)
            .containsExactlyInAnyOrder(tuple("jti-1", "The SET has the jti 'a\uFFFDb'"),
                    tuple("jti-2", "x".repeat(1023) + "\uFFFD"), tuple("jti-3", "half \uFFFD of a pair"));
    }

    @Test
    void legacyErrorDescriptionRequiresExplicitMigration() {
        String database = this.jdbc.databaseProductName();
        Assumptions.assumeTrue("MySQL".equals(database) || "MariaDB".equals(database));
        String table = JdbcSsfSchema.pollAckTable(PREFIX);
        String description = "The SET has the jti 'a\uFFFDb \u0436 \uD83D\uDE00'";
        // the identifiers were made exact by the statements of an earlier snapshot, the
        // description is as the installation created it
        this.jdbc.execute("ALTER TABLE " + table + " MODIFY ERROR_DESCRIPTION VARCHAR(1024) CHARACTER SET latin1");
        assertThatExceptionOfType(SsfJdbcException.class).isThrownBy(this::ackStore).withMessageContaining(table);
        migrateIdentifiers(table);
        JdbcSsfPollAckStore store = ackStore();
        store.record(ISSUER, SsfPendingAck.error("jti-\u0436", "invalid_request", description));
        assertThat(store.pending(ISSUER, 10)).extracting(SsfPendingAck::jti, SsfPendingAck::errorDescription)
            .containsExactly(tuple("jti-\u0436", description));
    }

    @Test
    void sessionWhoseIdLooksLikeTheHashOfAnotherIsNotRevokedWithIt() {
        JdbcSsfTokenRevocationStore store = revocationStore();
        String longSession = "s".repeat(300);
        String hash = JdbcSsfTokenRevocationStore.Kept.of(longSession).text();
        assertThat(hash).hasSize(64);
        store.revokeSession(ISSUER, longSession);
        store.revokeSubject(ISSUER, longSession, NOW);
        assertThat(this.jdbc.query("SELECT KIND FROM EASYSSF_REVOCATION WHERE ID = ?", (row) -> row.getString(1),
                stored(hash)))
            .containsExactlyInAnyOrder("SESSION/ID", "SUBJECT/ID");
        // the text the row of the long id holds is the id of another session
        assertThat(store.isSessionRevoked(ISSUER, hash)).isFalse();
        assertThat(store.getSubjectRevokedAt(ISSUER, hash)).isNull();
        assertThat(store.isRevoked(ISSUER, hash, hash, NOW.minusSeconds(1))).isFalse();
        assertThat(store.isSessionRevoked(ISSUER, longSession)).isTrue();
        assertThat(store.isRevoked(ISSUER, longSession, null, NOW.plusSeconds(60))).isTrue();
        assertThat(store.isRevoked(ISSUER, null, longSession, NOW.plusSeconds(60))).isFalse();
        // which can be revoked on its own
        store.revokeSession(ISSUER, hash);
        assertThat(store.isSessionRevoked(ISSUER, hash)).isTrue();
        assertThat(count("EASYSSF_REVOCATION")).isEqualTo(3);
        // an issuer is kept the same way
        String longIssuer = "https://idp.example/" + "t".repeat(300);
        store.revokeSession(longIssuer, "session-1");
        store.revokeSession(longIssuer, longSession);
        assertThat(store.isSessionRevoked(JdbcSsfTokenRevocationStore.Kept.of(longIssuer).text(), "session-1"))
            .isFalse();
        assertThat(store.isSessionRevoked(longIssuer, hash)).isFalse();
        assertThat(store.isSessionRevoked(longIssuer, longSession)).isTrue();
        assertThat(this.jdbc.query("SELECT KIND FROM EASYSSF_REVOCATION WHERE ISSUER = ?", (row) -> row.getString(1),
                stored(JdbcSsfTokenRevocationStore.Kept.of(longIssuer).text())))
            .containsExactlyInAnyOrder("SESSION/ISS", "SESSION/ISS+ID");
    }

    @Test
    void revocationsOfEarlierReleasesStayInEffectWhateverTheIdLooksLike() {
        assumeTablesOfEarlierReleases();
        // 0.9.0 kept every id as it is, under the kinds SESSION and SUBJECT
        long expiresAt = NOW.plusSeconds(3600).toEpochMilli();
        List<String> ids = List.of("ordinary", "easyssf:sha256:abc", "easyssf:sha256:" + "0".repeat(64), "0".repeat(64),
                "SESSION/ID");
        for (String id : ids) {
            for (String kind : List.of("SESSION", "SUBJECT")) {
                this.jdbc.update(
                        "INSERT INTO EASYSSF_REVOCATION (KIND, ISSUER, ID, REVOKED_AT, EXPIRES_AT) VALUES (?, ?, ?, ?, ?)",
                        kind, ISSUER, id, NOW.toEpochMilli(), expiresAt);
            }
        }
        JdbcSsfTokenRevocationStore store = revocationStore();
        for (String id : ids) {
            assertThat(store.isSessionRevoked(ISSUER, id)).as(id).isTrue();
            assertThat(store.getSubjectRevokedAt(ISSUER, id)).as(id).isEqualTo(NOW);
            assertThat(store.isRevoked(ISSUER, null, id, NOW.minusSeconds(1))).as(id).isTrue();
        }
        // and are renewed in their row
        store.revokeSession(ISSUER, "easyssf:sha256:abc");
        assertThat(count("EASYSSF_REVOCATION")).isEqualTo(2 * ids.size());
    }

    private List<String> statements(String resource) {
        try {
            String script = new String(getClass().getResourceAsStream(resource).readAllBytes(), StandardCharsets.UTF_8);
            return Arrays.stream(script.replaceAll("(?m)^--.*$", "").split(";"))
                .map(AbstractJdbcSsfStoresTests::normalize)
                .filter((statement) -> !statement.isEmpty())
                .toList();
        }
        catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String normalize(String statement) {
        return statement.replaceAll("\\s+", " ").trim();
    }

    @Test
    void preparingTablesIsRepeatableAndReportsMissingTables() {
        String database = this.jdbc.databaseProductName();
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.revocationTable(PREFIX),
                JdbcSsfSchema.createRevocationTable(PREFIX, database), true, null);
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.revocationTable(PREFIX),
                JdbcSsfSchema.createRevocationTable(PREFIX, database), false, null);
        assertThatIllegalStateException()
            .isThrownBy(() -> JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.revocationTable("OTHER_"),
                    JdbcSsfSchema.createRevocationTable("OTHER_", database), false, null))
            .withMessageContaining("OTHER_REVOCATION")
            // the schema of this database
            .withMessageContaining(JdbcSsfSchema.schemaLocation(database));
    }

    @Test
    void tablePrefixIsConfigurableButRestricted() {
        JdbcSsfSchema.prepareTable(this.jdbc, JdbcSsfSchema.processedSetTable("APP_SSF_"),
                JdbcSsfSchema.createProcessedSetTable("APP_SSF_", this.jdbc.databaseProductName()), true, null);
        JdbcSsfJtiDedupStore store = new JdbcSsfJtiDedupStore(this.jdbc, "APP_SSF_");
        assertThat(store.claim(set("jti-1")).isNew()).isTrue();
        assertThat(count("APP_SSF_PROCESSED_SET")).isEqualTo(1);
        assertThatIllegalArgumentException().isThrownBy(() -> new JdbcSsfJtiDedupStore(this.jdbc, "X; DROP TABLE Y;"));
    }

    @Test
    void setIsSeenBeforeOnceItWasRecorded() {
        JdbcSsfJtiDedupStore store = dedupStore();
        assertThat(store.claim(set("jti-1")).isNew()).isTrue();
        assertThat(store.claim(set("jti-1")).isNew()).isFalse();
        assertThat(store.claim(set("jti-2")).isNew()).isTrue();
        // a jti is only unique per issuer
        assertThat(store.claim(set("https://other.example", "jti-1")).isNew()).isTrue();
    }

    @Test
    void processedSetsAreSharedBetweenInstances() {
        assertThat(dedupStore().claim(set("jti-1")).isNew()).isTrue();
        assertThat(dedupStore().claim(set("jti-1")).isNew()).isFalse();
    }

    @Test
    void claimTellsWhetherAnotherInstanceIsOnTheSet() {
        JdbcSsfJtiDedupStore a = dedupStore();
        JdbcSsfJtiDedupStore b = dedupStore();
        SsfJtiDedupStore.Claim first = a.claim(set("jti-1"));
        assertThat(first.isNew()).isTrue();
        // handled right now by a: b leaves it alone
        assertThat(b.claim(set("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.inProgress());
        assertThat(a.claim(set("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.inProgress());
        a.processed(set("jti-1"), first);
        assertThat(b.claim(set("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.processed());
        // a failed handler forgets the claim, the redelivery is handled
        SsfJtiDedupStore.Claim second = a.claim(set("jti-2"));
        assertThat(second.isNew()).isTrue();
        a.forget(set("jti-2"), second);
        assertThat(b.claim(set("jti-2")).isNew()).isTrue();
        assertThat(this.jdbc.query("SELECT STATE FROM EASYSSF_PROCESSED_SET WHERE JTI = ?", (row) -> row.getString(1),
                stored("jti-1")))
            .containsExactly("PROCESSED");
    }

    @Test
    void abandonedClaimIsTakenOverAfterTheLease() {
        JdbcSsfJtiDedupStore crashed = dedupStore();
        JdbcSsfJtiDedupStore survivor = dedupStore();
        crashed.setLease(Duration.ofSeconds(30));
        survivor.setLease(Duration.ofSeconds(30));
        SsfJtiDedupStore.Claim abandoned = crashed.claim(set("jti-1"));
        assertThat(abandoned.isNew()).isTrue();
        this.clock.advance(Duration.ofSeconds(29));
        assertThat(survivor.claim(set("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.inProgress());
        this.clock.advance(Duration.ofSeconds(1));
        SsfJtiDedupStore.Claim takenOver = survivor.claim(set("jti-1"));
        assertThat(takenOver.isNew()).isTrue();
        assertThat(takenOver.token()).isNotEqualTo(abandoned.token());
        // the take-over renewed the claim
        assertThat(crashed.claim(set("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.inProgress());
        survivor.processed(set("jti-1"), takenOver);
        assertThat(crashed.claim(set("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.processed());
    }

    @Test
    void lateInstanceCanNeitherCompleteNorForgetAClaimTakenOverFromIt() {
        JdbcSsfJtiDedupStore late = dedupStore();
        JdbcSsfJtiDedupStore current = dedupStore();
        SsfJtiDedupStore.Claim lateClaim = late.claim(set("jti-1"));
        this.clock.advance(Duration.ofSeconds(60));
        SsfJtiDedupStore.Claim currentClaim = current.claim(set("jti-1"));
        assertThat(currentClaim.isNew()).isTrue();
        // the late instance's handlers succeed after the lease: the SET belongs to the
        // current holder, whose claim stays as it is
        late.processed(set("jti-1"), lateClaim);
        assertThat(state("jti-1")).isEqualTo("IN_PROGRESS");
        assertThat(late.claim(set("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.inProgress());
        // the late instance's handlers fail: the current claim is not deleted
        late.forget(set("jti-1"), lateClaim);
        assertThat(state("jti-1")).isEqualTo("IN_PROGRESS");
        current.processed(set("jti-1"), currentClaim);
        assertThat(state("jti-1")).isEqualTo("PROCESSED");
        // and a processed SET is not forgotten by a stale failure either
        late.forget(set("jti-1"), lateClaim);
        current.forget(set("jti-1"), currentClaim);
        assertThat(state("jti-1")).isEqualTo("PROCESSED");
    }

    @Test
    void processedAfterThePurgeRecordsTheSetAgain() {
        JdbcSsfJtiDedupStore store = dedupStore();
        SsfJtiDedupStore.Claim claim = store.claim(set("jti-1"));
        this.jdbc.update("DELETE FROM EASYSSF_PROCESSED_SET");
        store.processed(set("jti-1"), claim);
        assertThat(store.claim(set("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.processed());
    }

    @Test
    void tableOfAnOldReleaseIsRejectedWithTheStatementsToRun() {
        assumeTablesOfEarlierReleases();
        this.jdbc.execute("DROP TABLE EASYSSF_PROCESSED_SET");
        this.jdbc
            .execute("CREATE TABLE EASYSSF_PROCESSED_SET (ISSUER VARCHAR(255) NOT NULL, JTI VARCHAR(255) NOT NULL, "
                    + "PROCESSED_AT BIGINT NOT NULL, CONSTRAINT EASYSSF_PROCESSED_SET_PK PRIMARY KEY (ISSUER, JTI))");
        assertThatIllegalStateException().isThrownBy(() -> new JdbcSsfJtiDedupStore(this.jdbc, PREFIX))
            .withMessageContaining("ALTER TABLE EASYSSF_PROCESSED_SET ADD STATE")
            .withMessageContaining("RENAME COLUMN PROCESSED_AT TO STATE_CHANGED_AT")
            .withMessageContaining("migration/");
        this.jdbc.execute("ALTER TABLE EASYSSF_PROCESSED_SET ADD STATE VARCHAR(16) DEFAULT 'PROCESSED' NOT NULL");
        assertThatIllegalStateException().isThrownBy(() -> new JdbcSsfJtiDedupStore(this.jdbc, PREFIX))
            .withMessageContaining("[STATE_CHANGED_AT]");
        this.jdbc.execute("ALTER TABLE EASYSSF_PROCESSED_SET RENAME COLUMN PROCESSED_AT TO STATE_CHANGED_AT");
        // what MySQL and MariaDB need on top
        JdbcSsfSchema.exactIdentifierStatements("EASYSSF_PROCESSED_SET", this.jdbc.databaseProductName())
            .forEach(this.jdbc::execute);
        assertThat(new JdbcSsfJtiDedupStore(this.jdbc, PREFIX).claim(set("jti-1")).isNew()).isTrue();
    }

    @Test
    void forgottenSetIsNotSeenBefore() {
        JdbcSsfJtiDedupStore store = dedupStore();
        SsfJtiDedupStore.Claim claim = store.claim(set("jti-1"));
        store.forget(set("jti-1"), claim);
        assertThat(store.claim(set("jti-1")).isNew()).isTrue();
    }

    @Test
    void processedSetsAreForgottenAfterTheRetentionTime() {
        JdbcSsfJtiDedupStore store = dedupStore();
        store.processed(set("jti-1"), store.claim(set("jti-1")));
        this.clock.advance(Duration.ofHours(23));
        assertThat(store.claim(set("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.processed());
        this.clock.advance(Duration.ofHours(2));
        assertThat(store.claim(set("jti-1")).isNew()).isTrue();
        assertThat(count("EASYSSF_PROCESSED_SET")).isEqualTo(1);
    }

    @Test
    void revokedSessionRevokesItsTokensWheneverTheyWereIssued() {
        JdbcSsfTokenRevocationStore store = revocationStore();
        store.revokeSession(ISSUER, "session-1");
        assertThat(store.isSessionRevoked(ISSUER, "session-1")).isTrue();
        assertThat(store.isRevoked(ISSUER, "session-1", "alice", NOW.plusSeconds(60))).isTrue();
        assertThat(store.isRevoked(ISSUER, "session-2", "alice", NOW.minusSeconds(60))).isFalse();
        assertThat(store.isRevoked(ISSUER, null, null, NOW)).isFalse();
    }

    /**
     * The operations of the test, with something that happens right after a statement
     * ran: what another instance does between two statements of a store.
     */
    private SsfJdbcOperations interleaving(BiConsumer<String, Integer> afterUpdate) {
        SsfJdbcOperations real = this.jdbc;
        return new SsfJdbcOperations() {
            @Override
            public int update(String sql, Object... args) {
                int updated = real.update(sql, args);
                afterUpdate.accept(sql, updated);
                return updated;
            }

            @Override
            public <T> List<T> query(String sql, SsfJdbcRowMapper<T> mapper, Object... args) {
                return real.query(sql, mapper, args);
            }

            @Override
            public <T> List<T> query(String sql, int maxRows, SsfJdbcRowMapper<T> mapper, Object... args) {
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

            @Override
            public String databaseProductName() {
                return real.databaseProductName();
            }
        };
    }

    /**
     * Two instances get a revocation of the same subject at the same moment, the events
     * of two sessions for instance. The one with the more recent time finds no row yet,
     * and the other one writes its older row before the first goes on.
     */
    @Test
    void mostRecentOfRevocationsThatArriveAtTheSameMomentIsKept() {
        JdbcSsfTokenRevocationStore other = revocationStore();
        Instant older = NOW.minusSeconds(60);
        String update = SsfReceiverJdbcStatements.of(PREFIX).revocationUpdate();
        AtomicBoolean interleaved = new AtomicBoolean();
        JdbcSsfTokenRevocationStore store = new JdbcSsfTokenRevocationStore(interleaving((sql, updated) -> {
            if (sql.equals(update) && updated == 0 && interleaved.compareAndSet(false, true)) {
                other.revokeSubject(ISSUER, "alice", older);
            }
        }), PREFIX, Duration.ofMinutes(10));
        store.setClock(this.clock);

        store.revokeSubject(ISSUER, "alice", NOW);

        assertThat(interleaved).isTrue();
        // a token issued between the two revocations is revoked: the older row alone
        // would let it through
        assertThat(store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(NOW);
        assertThat(store.isRevoked(ISSUER, null, "alice", NOW.minusSeconds(30))).isTrue();
    }

    @Test
    void revocationThatLosesTheInsertToAMoreRecentOneLeavesThatOne() {
        JdbcSsfTokenRevocationStore other = revocationStore();
        Instant later = NOW.plusSeconds(60);
        String update = SsfReceiverJdbcStatements.of(PREFIX).revocationUpdate();
        AtomicBoolean interleaved = new AtomicBoolean();
        JdbcSsfTokenRevocationStore store = new JdbcSsfTokenRevocationStore(interleaving((sql, updated) -> {
            if (sql.equals(update) && updated == 0 && interleaved.compareAndSet(false, true)) {
                this.clock.advance(Duration.ofMinutes(1));
                other.revokeSubject(ISSUER, "alice", later);
            }
        }), PREFIX, Duration.ofMinutes(10));
        store.setClock(this.clock);

        store.revokeSubject(ISSUER, "alice", NOW);

        assertThat(interleaved).isTrue();
        assertThat(store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(later);
        // The second instance recorded its revocation a minute later and keeps it for ten
        // minutes.
        this.clock.advance(Duration.ofMinutes(9).plusSeconds(30));
        assertThat(store.isRevoked(ISSUER, null, "alice", NOW.plusSeconds(15))).isTrue();
    }

    /**
     * Some drivers count the rows an update changed and not the ones it matched (MySQL
     * Connector/J with useAffectedRows): a revocation that is there already, or a more
     * recent one, then looks like no row. It is recorded all the same, and is not tried
     * until the store gives up.
     */
    @Test
    void revocationThatChangesNothingIsRecordedWhateverTheDriverCounts() {
        String table = JdbcSsfSchema.revocationTable(PREFIX);
        SsfJdbcOperations real = this.jdbc;
        JdbcSsfTokenRevocationStore store = new JdbcSsfTokenRevocationStore(new SsfJdbcOperations() {
            @Override
            public int update(String sql, Object... args) {
                int updated = real.update(sql, args);
                // as a driver that counts changed rows answers when nothing changed
                return sql.startsWith("UPDATE " + table) ? 0 : updated;
            }

            @Override
            public <T> List<T> query(String sql, SsfJdbcRowMapper<T> mapper, Object... args) {
                return real.query(sql, mapper, args);
            }

            @Override
            public <T> List<T> query(String sql, int maxRows, SsfJdbcRowMapper<T> mapper, Object... args) {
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

            @Override
            public String databaseProductName() {
                return real.databaseProductName();
            }
        }, PREFIX, Duration.ofMinutes(10));
        store.setClock(this.clock);
        store.revokeSubject(ISSUER, "alice", NOW);
        // the same again, and one that was delivered late
        store.revokeSubject(ISSUER, "alice", NOW);
        store.revokeSubject(ISSUER, "alice", NOW.minusSeconds(60));
        assertThat(store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(NOW);
    }

    @Test
    void revokedSubjectRevokesTokensIssuedUpToTheRevocation() {
        JdbcSsfTokenRevocationStore store = revocationStore();
        store.revokeSubject(ISSUER, "alice", NOW);
        assertThat(store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(NOW);
        assertThat(store.isRevoked(ISSUER, "session-1", "alice", NOW.minusSeconds(60))).isTrue();
        assertThat(store.isRevoked(ISSUER, "session-1", "alice", NOW)).isTrue();
        assertThat(store.isRevoked(ISSUER, "session-1", "alice", null)).isTrue();
        assertThat(store.isRevoked(ISSUER, "session-2", "alice", NOW.plusSeconds(1))).isFalse();
        assertThat(store.isRevoked(ISSUER, "session-3", "bob", NOW.minusSeconds(60))).isFalse();
        // a session and a subject may have the same identifier
        assertThat(store.isSessionRevoked(ISSUER, "alice")).isFalse();
        // revocations are scoped to the issuer
        assertThat(store.getSubjectRevokedAt("https://other.example", "alice")).isNull();
        assertThat(store.isRevoked("https://other.example", "session-1", "alice", NOW.minusSeconds(60))).isFalse();
        assertThat(store.isRevoked(null, "session-1", "alice", NOW.minusSeconds(60))).isFalse();
    }

    @Test
    void sessionsAndSubjectsWhoseIdAColumnCannotKeepAreRevokedLikeAnyOther() {
        JdbcSsfTokenRevocationStore store = revocationStore();
        // longer than the column, and U+0000, which PostgreSQL keeps in no text column
        String longSession = "s".repeat(300);
        String nulSession = "session-\u0000-1";
        String longSubject = "https://idp.example/users/" + "u".repeat(300);
        store.revokeSession(ISSUER, longSession);
        store.revokeSession(ISSUER, nulSession);
        store.revokeSubject(ISSUER, longSubject, NOW);
        // revoked again: the same row
        store.revokeSession(ISSUER, longSession);
        assertThat(count("EASYSSF_REVOCATION")).isEqualTo(3);

        assertThat(store.isSessionRevoked(ISSUER, longSession)).isTrue();
        assertThat(store.isSessionRevoked(ISSUER, nulSession)).isTrue();
        assertThat(store.getSubjectRevokedAt(ISSUER, longSubject)).isEqualTo(NOW);
        assertThat(store.isRevoked(ISSUER, null, longSubject, NOW.minusSeconds(1))).isTrue();
        // not the ones that share what a column would have kept of them
        assertThat(store.isSessionRevoked(ISSUER, "s".repeat(301))).isFalse();
        assertThat(store.isSessionRevoked(ISSUER, "s".repeat(255))).isFalse();
        assertThat(store.isSessionRevoked(ISSUER, "session-\u0000-2")).isFalse();
        assertThat(store.isSessionRevoked(ISSUER, "session-")).isFalse();
        assertThat(store.getSubjectRevokedAt(ISSUER, longSubject + "x")).isNull();
        // an issuer is kept the same way
        String longIssuer = "https://idp.example/" + "t".repeat(300);
        store.revokeSession(longIssuer, "session-1");
        assertThat(store.isSessionRevoked(longIssuer, "session-1")).isTrue();
        assertThat(store.isSessionRevoked(longIssuer + "x", "session-1")).isFalse();
        // an id of 255 characters is kept as it is
        store.revokeSession(ISSUER, "k".repeat(255));
        assertThat(this.jdbc.query("SELECT ID FROM EASYSSF_REVOCATION WHERE ID = ?", (row) -> row.getString(1),
                stored("k".repeat(255))))
            .hasSize(1);
        // text that is not Unicode, as the sid of an access token may be: told apart
        assertThat(JdbcSsfTokenRevocationStore.Kept.of("\uD800")).matches(JdbcSsfTokenRevocationStore.Kept::hashed)
            .isNotEqualTo(JdbcSsfTokenRevocationStore.Kept.of("\uD801"));
        assertThat(store.isSessionRevoked(ISSUER, "\uD800")).isFalse();
    }

    @Test
    void revocationsAreSharedBetweenInstances() {
        revocationStore().revokeSession(ISSUER, "session-1");
        revocationStore().revokeSubject(ISSUER, "alice", NOW);
        JdbcSsfTokenRevocationStore other = revocationStore();
        assertThat(other.isRevoked(ISSUER, "session-1", "bob", NOW)).isTrue();
        assertThat(other.isRevoked(ISSUER, "session-2", "alice", NOW.minusSeconds(1))).isTrue();
    }

    @Test
    void eventDeliveredLateDoesNotShortenMoreRecentRevocation() {
        JdbcSsfTokenRevocationStore store = revocationStore();
        store.revokeSubject(ISSUER, "alice", NOW);
        store.revokeSubject(ISSUER, "alice", NOW.minusSeconds(120));
        assertThat(store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(NOW);
        store.revokeSubject(ISSUER, "alice", NOW.plusSeconds(30));
        assertThat(store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(NOW.plusSeconds(30));
        assertThat(count("EASYSSF_REVOCATION")).isEqualTo(1);
    }

    @Test
    void revocationsExpireAndAreRemoved() {
        JdbcSsfTokenRevocationStore store = revocationStore();
        store.revokeSession(ISSUER, "session-1");
        store.revokeSubject(ISSUER, "alice", NOW);
        this.clock.advance(Duration.ofMinutes(9));
        assertThat(store.isSessionRevoked(ISSUER, "session-1")).isTrue();
        assertThat(store.getSubjectRevokedAt(ISSUER, "alice")).isEqualTo(NOW);
        this.clock.advance(Duration.ofMinutes(2));
        assertThat(store.isSessionRevoked(ISSUER, "session-1")).isFalse();
        assertThat(store.getSubjectRevokedAt(ISSUER, "alice")).isNull();
        assertThat(store.isRevoked(ISSUER, "session-1", "alice", NOW.minusSeconds(60))).isFalse();
        store.revokeSession(ISSUER, "session-2");
        assertThat(this.jdbc.query("SELECT ID FROM EASYSSF_REVOCATION", (row) -> read(row.getString(1))))
            .containsExactly("session-2");
    }

    @Test
    void acknowledgementsWaitUntilRemovedAndAreSharedBetweenInstances() {
        JdbcSsfPollAckStore store = ackStore();
        store.record(ISSUER, SsfPendingAck.ack("jti-1"));
        this.clock.advance(Duration.ofSeconds(1));
        store.record(ISSUER, SsfPendingAck.error("jti-2", "invalid_request", "not a SET"));
        store.record(ISSUER, SsfPendingAck.ack("jti-2"));
        store.record("https://other.example", SsfPendingAck.ack("jti-1"));

        assertThat(ackStore().size(ISSUER)).isEqualTo(2);
        List<SsfPendingAck> pending = ackStore().pending(ISSUER, 10);
        assertThat(pending).extracting(SsfPendingAck::jti).containsExactly("jti-1", "jti-2");
        assertThat(pending.get(0).isError()).isFalse();
        assertThat(pending.get(1).errorCode()).isEqualTo("invalid_request");
        assertThat(pending.get(1).errorDescription()).isEqualTo("not a SET");
        assertThat(ackStore().pending(ISSUER, 1)).extracting(SsfPendingAck::jti).containsExactly("jti-1");

        ackStore().remove(ISSUER, List.of("jti-1", "jti-unknown"));
        assertThat(ackStore().pending(ISSUER, 10)).extracting(SsfPendingAck::jti).containsExactly("jti-2");
        assertThat(ackStore().size("https://other.example")).isEqualTo(1);
    }

    @Test
    void manyAcknowledgementsAreListedWithALimitAndRemovedInChunks() {
        JdbcSsfPollAckStore store = ackStore();
        store.setDeleteBatchSize(50);
        for (int i = 0; i < 250; i++) {
            store.record(ISSUER, SsfPendingAck.ack("jti-%03d".formatted(i)));
            this.clock.advance(Duration.ofMillis(1));
        }
        assertThat(store.size(ISSUER)).isEqualTo(250);
        List<SsfPendingAck> pending = store.pending(ISSUER, 120);
        assertThat(pending).hasSize(120);
        assertThat(pending.get(0).jti()).isEqualTo("jti-000");
        assertThat(pending.get(119).jti()).isEqualTo("jti-119");

        store.remove(ISSUER, pending.stream().map(SsfPendingAck::jti).toList());
        assertThat(store.size(ISSUER)).isEqualTo(130);
        assertThat(store.pending(ISSUER, 1).get(0).jti()).isEqualTo("jti-120");
        store.remove(ISSUER, List.of());
        assertThat(store.size(ISSUER)).isEqualTo(130);
    }

    @Test
    void longErrorDescriptionsAreCut() {
        JdbcSsfPollAckStore store = ackStore();
        store.record(ISSUER, SsfPendingAck.error("jti-1", "invalid_request", "x".repeat(5000)));
        assertThat(store.pending(ISSUER, 1).get(0).errorDescription()).hasSize(1024);
    }

    @Test
    void acknowledgementsAreForgottenAfterTheRetentionTime() {
        JdbcSsfPollAckStore store = ackStore();
        store.record(ISSUER, SsfPendingAck.ack("old"));
        this.clock.advance(Duration.ofHours(12));
        store.record(ISSUER, SsfPendingAck.ack("recent"));
        this.clock.advance(Duration.ofHours(12).plusSeconds(1));
        assertThat(store.purgeExpired()).isEqualTo(1);
        assertThat(store.pending(ISSUER, 10)).extracting(SsfPendingAck::jti).containsExactly("recent");
        // writing purges as well, at most once a minute
        this.clock.advance(Duration.ofDays(1));
        store.record(ISSUER, SsfPendingAck.ack("newer"));
        assertThat(store.pending(ISSUER, 10)).extracting(SsfPendingAck::jti).containsExactly("newer");
    }

    @Test
    void purgeExpiredDeletesOnlyTheExpiredRows() {
        // processed SETs are retained for a day in this test
        JdbcSsfJtiDedupStore dedupStore = dedupStore();
        dedupStore.claim(set("old"));
        this.clock.advance(Duration.ofHours(12));
        dedupStore.claim(set("recent"));
        this.clock.advance(Duration.ofHours(12).plusSeconds(1));
        assertThat(dedupStore.purgeExpired()).isEqualTo(1);
        assertThat(this.jdbc.query("SELECT JTI FROM EASYSSF_PROCESSED_SET", (row) -> read(row.getString(1))))
            .containsExactly("recent");
        assertThat(dedupStore.purgeExpired()).isZero();

        // revocations for ten minutes
        JdbcSsfTokenRevocationStore revocationStore = revocationStore();
        revocationStore.revokeSession(ISSUER, "old-session");
        this.clock.advance(Duration.ofMinutes(5));
        revocationStore.revokeSession(ISSUER, "recent-session");
        this.clock.advance(Duration.ofMinutes(5));
        assertThat(revocationStore.purgeExpired()).isEqualTo(1);
        assertThat(this.jdbc.query("SELECT ID FROM EASYSSF_REVOCATION", (row) -> read(row.getString(1))))
            .containsExactly("recent-session");
        assertThat(revocationStore.purgeExpired()).isZero();
    }

    @Test
    void cleanupPurgesAllStoresAndRunsOnlyWhenEnabled() {
        JdbcSsfJtiDedupStore dedupStore = dedupStore();
        JdbcSsfTokenRevocationStore revocationStore = revocationStore();
        dedupStore.claim(set("old"));
        revocationStore.revokeSession(ISSUER, "old-session");
        this.clock.advance(Duration.ofDays(2));

        JdbcSsfStoreCleanup off = new JdbcSsfStoreCleanup(List.of(dedupStore, revocationStore), Duration.ZERO);
        assertThat(off.isEnabled()).isFalse();
        off.start();
        assertThat(off.isRunning()).isFalse();
        assertThat(off.purgeExpired()).isEqualTo(2);

        JdbcSsfStoreCleanup cleanup = new JdbcSsfStoreCleanup(List.of(dedupStore, revocationStore),
                Duration.ofMinutes(15));
        assertThat(cleanup.isEnabled()).isTrue();
        cleanup.start();
        assertThat(cleanup.isRunning()).isTrue();
        cleanup.stop();
        assertThat(cleanup.isRunning()).isFalse();
    }

    private int count(String table) {
        return this.jdbc.query("SELECT COUNT(*) FROM " + table, (row) -> row.getInt(1)).get(0);
    }

    private String state(String jti) {
        return this.jdbc
            .query("SELECT STATE FROM EASYSSF_PROCESSED_SET WHERE JTI = ?", (row) -> row.getString(1), stored(jti))
            .get(0);
    }

    @Test
    void issuerThatTheColumnCannotKeepIsRefusedWithAMessageThatSaysSo() {
        // as a poll endpoint with a secret in its query, which the message is not to show
        String longIssuer = "https://idp.example/poll?token=s3cret&pad=" + "t".repeat(240);
        assertThat(longIssuer.length()).isGreaterThan(255);
        assertThatIllegalArgumentException().isThrownBy(() -> dedupStore().claim(set(longIssuer, "jti-1")))
            .withMessageContaining("255")
            .withMessageContaining(JdbcSsfSchema.processedSetTable(PREFIX))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("s3cret").doesNotContain("idp.example"));
        JdbcSsfPollAckStore acks = ackStore();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> acks.record(longIssuer, new SsfPendingAck("jti-1", null, null)))
            .withMessageContaining("255")
            .withMessageContaining(JdbcSsfSchema.pollAckTable(PREFIX))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("s3cret").doesNotContain("idp.example"));
        assertThatIllegalArgumentException().isThrownBy(() -> acks.pending(longIssuer, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> acks.size(longIssuer));
        assertThatIllegalArgumentException().isThrownBy(() -> acks.remove(longIssuer, List.of("jti-1")));
        // which an integration asks when it starts
        assertThatIllegalArgumentException().isThrownBy(() -> dedupStore().requireStorableIssuer(longIssuer));
        assertThatIllegalArgumentException().isThrownBy(() -> acks.requireStorableIssuer(longIssuer));
        acks.requireStorableIssuer("https://idp.example");
        // one of 255 characters is kept
        String longest = "https://idp.example/" + "t".repeat(235);
        assertThat(longest).hasSize(255);
        assertThat(dedupStore().claim(set(longest, "jti-1")).isNew()).isTrue();
        acks.record(longest, new SsfPendingAck("jti-1", null, null));
        assertThat(acks.size(longest)).isEqualTo(1);
    }

    @Test
    void issuerOfAsManyCharactersAsTheColumnKeepsIsNotRefusedForACharacterThatIsTwoInJava() {
        // 255 characters as PostgreSQL, MySQL and MariaDB count them, and 256 for
        // String.length: a key outside of the Basic Multilingual Plane; as a poll
        // endpoint with a secret in its query
        String issuer = "https://idp.example/\uD83D\uDD11?token=s3cret&pad=" + "t".repeat(216);
        assertThat(issuer.codePointCount(0, issuer.length())).isEqualTo(255);
        assertThat(issuer).hasSize(256);
        JdbcSsfPollAckStore acks = ackStore();
        if (List.of("PostgreSQL", "MySQL", "MariaDB", "Oracle").contains(this.jdbc.databaseProductName())) {
            assertThat(dedupStore().claim(set(issuer, "jti-1")).isNew()).isTrue();
            acks.record(issuer, new SsfPendingAck("jti-1", null, null));
            assertThat(acks.pending(issuer, 10)).hasSize(1);
            return;
        }
        // a database that counts such a character as two is not left to refuse it:
        // H2 quotes the value in its error, and with it the secret
        assertThatIllegalArgumentException().isThrownBy(() -> dedupStore().claim(set(issuer, "jti-1")))
            .withMessageContaining("255")
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("s3cret"));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> acks.record(issuer, new SsfPendingAck("jti-1", null, null)))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("s3cret"));
        assertThatIllegalArgumentException().isThrownBy(() -> acks.pending(issuer, 10));
        // one unit less is kept
        String shorter = issuer.substring(0, issuer.length() - 1);
        assertThat(dedupStore().claim(set(shorter, "jti-1")).isNew()).isTrue();
    }

    private static SsfEventToken set(String jti) {
        return set("https://idp.example", jti);
    }

    private static SsfEventToken set(String issuer, String jti) {
        return new SsfEventToken(jti, issuer, NOW, List.of(), Map.of(), null, null, Map.of());
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            this.now = this.now.plus(duration);
        }

        @Override
        public Instant instant() {
            return this.now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

    }

}
