package org.easyssf.transmitter.jdbc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * How the databases plan the statements of the outbox when the table is large: none of
 * the statements a drainer runs with every tick may read the whole table. The outbox is
 * loaded with what a busy transmitter has, most of it delivered and kept for a while,
 * some of it waiting, a little claimed and given up, for many streams. The plans and how
 * long the statements take are printed and written to
 * {@code target/outbox-query-plans-<database>.txt}, for a person to read: the times say
 * nothing by themselves, they differ with the machine.
 *
 * <p>
 * Tagged {@code database-performance}: no build runs it, the profile
 * {@code database-performance-tests} does (Docker required). The number of entries is
 * {@code easyssf.test.outbox.entries}, 200000 by default and a million at most.
 */
@Tag("database-performance")
class OutboxQueryPlanTests {

    private static final String TABLE = JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX + "OUTBOX";

    private static final int ENTRIES = Integer.getInteger("easyssf.test.outbox.entries", 200_000);

    /** what {@link #load} can make */
    private static final int MAX_ENTRIES = 1_000_000;

    /** the streams the entries are for, of both kinds */
    private static final int OWNERS = 400;

    private static final long NOW = 1_800_000_000_000L;

    private static final String KIND = SsfOutboxKinds.PUSH;

    @ParameterizedTest
    @EnumSource(names = { "POSTGRESQL", "MYSQL", "MARIADB" })
    void statementsOfTheDrainerDoNotReadTheWholeOutbox(TestDatabase database) throws Exception {
        SsfJdbcOperations jdbc = database.withTables();
        load(jdbc);
        // what the planner goes by
        jdbc.execute((database == TestDatabase.POSTGRESQL) ? "ANALYZE " + TABLE : "ANALYZE TABLE " + TABLE);
        SsfTransmitterJdbcStatements sql = SsfJdbcDialect.of(jdbc.databaseProductName())
            .statements(JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX);
        String owner = pad("owner-7");

        if (ENTRIES >= OWNERS * 100) {
            assertThat(rows(database, sql.outboxSelectPending(), args(SsfOutboxKinds.POLL, owner)))
                .as("pending entries for the measured poll stream")
                .isNotEmpty();
        }

        Map<String, Object[]> statements = new LinkedHashMap<>();
        statements.put("due " + sql.outboxSelectDue(false), args(KIND, NOW, NOW));
        statements.put("heads " + sql.outboxSelectHeads(false, 0), args(KIND, NOW, NOW, NOW, NOW));
        statements.put("busyOwners " + sql.outboxSelectBusyOwners(), args(KIND, "this-tick", NOW));
        statements.put("pendingOfOwner " + sql.outboxSelectPending(), args(SsfOutboxKinds.POLL, owner));
        statements.put("countOfOwner " + sql.outboxCount(), args(SsfOutboxKinds.POLL, owner, "PENDING"));
        statements.put("expired " + sql.outboxSelectExpired(false), args(KIND, NOW - 86_400_000L, NOW));
        statements.put("purge " + sql.outboxPurge(false), args(KIND, "DELIVERED", NOW - 3_600_000L));
        statements.put("countByStatus " + sql.outboxCountByStatus(false), args(KIND));
        statements.put("byDedupKey " + sql.outboxSelectByDedupKey(), args(pad("dedup-4711")));
        // of one transmitter among several in the database, by its issuer
        String issuer = pad("issuer-1");
        statements.put("countByStatusOfIssuer " + sql.outboxCountByStatus(true), args(KIND, issuer));
        statements.put("dueOfIssuer " + sql.outboxSelectDue(true), args(KIND, NOW, NOW, issuer));
        statements.put("headsOfIssuer " + sql.outboxSelectHeads(true, 0), args(KIND, NOW, NOW, issuer, NOW, NOW));

        StringBuilder report = new StringBuilder(
                database + ", " + ENTRIES + " entries, " + OWNERS + " owners\n" + counts(database) + "\n\n");
        boolean usesIssuerIndex = false;
        List<String> wholeTable = new ArrayList<>();
        for (Map.Entry<String, Object[]> statement : statements.entrySet()) {
            String name = statement.getKey().substring(0, statement.getKey().indexOf(' '));
            String text = statement.getKey().substring(name.length() + 1);
            List<Map<String, String>> plan = rows(database, "EXPLAIN " + text, statement.getValue());
            if (name.equals("countByStatusOfIssuer")) {
                // MySQL and MariaDB also list the indexes they did not choose in
                // possible_keys.
                usesIssuerIndex = (database == TestDatabase.POSTGRESQL) ? plan.stream()
                    .anyMatch((row) -> row.toString().toLowerCase(Locale.ROOT).contains("easyssf_outbox_issuer"))
                        : plan.stream().anyMatch((row) -> "EASYSSF_OUTBOX_ISSUER".equalsIgnoreCase(row.get("key")));
            }
            boolean scan = readsTheWholeTable(database, plan);
            report.append("== ").append(name).append(scan ? "   <-- reads the whole table" : "").append('\n');
            report.append(text).append('\n');
            plan.forEach((row) -> report.append("   ").append(row).append('\n'));
            if (!text.startsWith("DELETE")) {
                report.append("   ").append(millis(database, text, statement.getValue())).append(" ms (median of 5)\n");
            }
            report.append('\n');
            if (scan || readsTooManyRows(database, name, plan)) {
                wholeTable.add(name);
            }
        }
        System.out.println(report);
        write(database, report.toString());
        // the count for the health and the metrics reads every entry of a kind by what
        // it asks; everything else finds its entries by an index
        assertThat(wholeTable).as("statements that read the whole outbox on " + database + ", see the report")
            .isSubsetOf("countByStatus");
        assertThat(usesIssuerIndex).as("the count of one issuer on " + database + ", see the report").isTrue();
    }

    /**
     * Entries by their number: nine in ten delivered, of the rest most waiting, some
     * held, a few given up, and of those that wait one in fifty claimed by another tick.
     */
    private static void load(SsfJdbcOperations jdbc) {
        // the numbers below have six digits: more entries than that would not be made,
        // and the report would name a size the outbox does not have
        assertThat(ENTRIES).as("easyssf.test.outbox.entries").isBetween(1, MAX_ENTRIES);
        String digits = "(SELECT 0 AS d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4"
                + " UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9)";
        String numbers = "(SELECT a.d + 10 * b.d + 100 * c.d + 1000 * e.d + 10000 * f.d + 100000 * g.d AS n FROM "
                + digits + " a CROSS JOIN " + digits + " b CROSS JOIN " + digits + " c CROSS JOIN " + digits
                + " e CROSS JOIN " + digits + " f CROSS JOIN " + digits + " g) numbers";
        // Rotate the status of each owner on every pass through the streams. Using
        // n modulo 100 directly gives all 500 entries of owner 7 the same status.
        String entries = "(SELECT n, MOD(n, " + OWNERS + ") AS stream_no, MOD(n + FLOOR(n / " + OWNERS
                + ".0), 100) AS bucket FROM " + numbers + " WHERE n < " + ENTRIES + ") entries";
        String status = "CASE WHEN bucket < 90 THEN 'DELIVERED' WHEN bucket < 97 THEN 'PENDING'"
                + " WHEN bucket < 99 THEN 'HELD' ELSE 'DEAD_LETTER' END";
        String claimed = "bucket >= 90 AND bucket < 97 AND MOD(n, 5000) < 100";
        jdbc.update("INSERT INTO " + TABLE + " (ID, KIND, ISSUER_KEY, ISSUER, OWNER_KEY, OWNER_NAME, DEDUP_KEY,"
                + " CORRELATION_ID, ENTRY_TYPE, STATUS, PAYLOAD, ATTEMPTS, NEXT_ATTEMPT_AT, CREATED_AT, SETTLED_AT,"
                + " CLAIM_TOKEN, CLAIMED_UNTIL) SELECT CONCAT('id-', n)," + " CASE WHEN MOD(n, 2) = 0 THEN '"
                + SsfOutboxKinds.PUSH + "' ELSE '" + SsfOutboxKinds.POLL + "' END,"
                + " RPAD(CONCAT('issuer-', MOD(stream_no, 3), '-'), 64, 'x'), CONCAT('https://issuer.example/', MOD(stream_no, 3)),"
                + " RPAD(CONCAT('owner-', stream_no, '-'), 64, 'x'), CONCAT('stream-', stream_no),"
                + " RPAD(CONCAT('dedup-', n, '-'), 64, 'x'), CONCAT('jti-', n), 'CaepSessionRevoked', " + status + ","
                + " RPAD('set', 900, 'x'), 0, " + (NOW - 1000) + " + MOD(n, 7) * 400, " + (NOW - 7_200_000L) + " + n,"
                + " CASE WHEN bucket < 90 OR bucket = 99 THEN " + (NOW - 3_700_000L) + " + n * (3600000 / " + ENTRIES
                + ") ELSE NULL END," + " CASE WHEN " + claimed + " THEN 'another-tick' ELSE NULL END," + " CASE WHEN "
                + claimed + " THEN " + (NOW + 30_000) + " ELSE NULL END FROM " + entries);
    }

    private static String pad(String key) {
        return (key + "-" + "x".repeat(64)).substring(0, 64);
    }

    private static Object[] args(Object... args) {
        return args;
    }

    private static String counts(TestDatabase database) throws SQLException {
        return rows(database,
                "SELECT KIND, STATUS, COUNT(*) AS ENTRIES FROM " + TABLE
                        + " GROUP BY KIND, STATUS ORDER BY KIND, STATUS",
                new Object[0])
            .stream()
            .map(Object::toString)
            .collect(Collectors.joining("\n"));
    }

    /**
     * PostgreSQL says {@code Seq Scan} for a table it reads as a whole; MySQL and MariaDB
     * say {@code ALL} in the column {@code type}, and {@code index} for an index they
     * read as a whole, which is as much.
     */
    private static boolean readsTheWholeTable(TestDatabase database, List<Map<String, String>> plan) {
        if (database == TestDatabase.POSTGRESQL) {
            return plan.stream().anyMatch((row) -> row.toString().contains("Seq Scan"));
        }
        return plan.stream()
            .anyMatch((row) -> "ALL".equalsIgnoreCase(row.get("type")) || "index".equalsIgnoreCase(row.get("type")));
    }

    /**
     * MySQL and MariaDB say {@code ref} or {@code range} also for an index they read most
     * of: an index on the kind alone finds half of the outbox that way. What they expect
     * to read says more, the column {@code rows}: a statement of a tick is to look at the
     * entries that wait or are due to be removed, a small part of the table.
     */
    private static boolean readsTooManyRows(TestDatabase database, String name, List<Map<String, String>> plan) {
        if (database == TestDatabase.POSTGRESQL || name.startsWith("countByStatus")) {
            return false;
        }
        return plan.stream()
            .map((row) -> row.get("rows"))
            .anyMatch((rows) -> rows != null && Long.parseLong(rows) > ENTRIES / 5);
    }

    private static long millis(TestDatabase database, String sql, Object[] args) throws SQLException {
        long[] taken = new long[5];
        for (int i = 0; i < taken.length; i++) {
            long start = System.nanoTime();
            try (Connection connection = database.current().getConnection();
                    PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, args);
                // as a drainer does: a batch, and no more of the result
                statement.setMaxRows(100);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        result.getObject(1);
                    }
                }
            }
            taken[i] = (System.nanoTime() - start) / 1_000_000;
        }
        Arrays.sort(taken);
        return taken[taken.length / 2];
    }

    private static List<Map<String, String>> rows(TestDatabase database, String sql, Object[] args)
            throws SQLException {
        List<Map<String, String>> rows = new ArrayList<>();
        try (Connection connection = database.current().getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            try (ResultSet result = statement.executeQuery()) {
                ResultSetMetaData columns = result.getMetaData();
                while (result.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    for (int i = 1; i <= columns.getColumnCount(); i++) {
                        String value = result.getString(i);
                        if (value != null) {
                            row.put(columns.getColumnLabel(i).toLowerCase(Locale.ROOT), value);
                        }
                    }
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    private static void bind(PreparedStatement statement, Object[] args) throws SQLException {
        for (int i = 0; i < args.length; i++) {
            statement.setObject(i + 1, args[i]);
        }
    }

    private static void write(TestDatabase database, String report) throws IOException {
        Path target = Path.of("target");
        if (Files.isDirectory(target)) {
            Files.writeString(target.resolve("outbox-query-plans-" + database.name().toLowerCase(Locale.ROOT) + ".txt"),
                    report);
        }
    }

}
