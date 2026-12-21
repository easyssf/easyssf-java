package org.easyssf.receiver.jdbc;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.easyssf.core.support.SsfAssert;

/**
 * The tables of the JDBC stores. The same statements, with the default table prefix, are
 * available as {@code schema.sql} next to this class
 * ({@code classpath:org/easyssf/receiver/jdbc/schema.sql}) to create the tables with a
 * schema migration tool.
 *
 * <p>
 * The tables keep identifiers: the issuer and the {@code jti} of a SET, the id of a
 * session, a subject. These are compared exactly, a {@code jti} is case-sensitive (RFC
 * 7519, section 4.1.7). A database whose default collation compares without regard to
 * case or accents, as MySQL's does, would take two of them for one, see
 * {@link #comparesIdentifiersExactly}; {@link #exactIdentifierStatements} are the
 * statements that change that on MySQL and on MariaDB, which {@code schema-mysql.sql} and
 * {@code schema-mariadb.sql} next to this class hold for the default table prefix.
 */
public final class JdbcSsfSchema {

    /**
     * The default prefix of the table names.
     */
    public static final String DEFAULT_TABLE_PREFIX = "EASYSSF_";

    /**
     * Where the statements are, for messages.
     */
    public static final String SCHEMA_LOCATION = "classpath:org/easyssf/receiver/jdbc/schema.sql";

    /**
     * Where the versioned migration scripts are, one per release that changed the schema,
     * named for Flyway ({@code V0_1_0__...sql}) and plain SQL for any other tool.
     */
    public static final String MIGRATION_LOCATION = "classpath:org/easyssf/receiver/jdbc/migration/";

    /**
     * Where the statements are that make MySQL compare the identifiers exactly, to run
     * after those of {@link #SCHEMA_LOCATION}.
     */
    public static final String MYSQL_SCHEMA_LOCATION = "classpath:org/easyssf/receiver/jdbc/schema-mysql.sql";

    /**
     * Where the statements are that make MariaDB compare the identifiers exactly, to run
     * after those of {@link #SCHEMA_LOCATION}.
     */
    public static final String MARIADB_SCHEMA_LOCATION = "classpath:org/easyssf/receiver/jdbc/schema-mariadb.sql";

    private static final String PROCESSED_SET = "PROCESSED_SET";

    private static final String REVOCATION = "REVOCATION";

    private static final String POLL_ACK = "POLL_ACK";

    private static final String MYSQL = "MySQL";

    private static final String MARIADB = "MariaDB";

    /**
     * A column a current table has and the statement that adds it to a table of an older
     * release.
     *
     * @param column the name of the column
     * @param statement the {@code ALTER TABLE} that adds it, with a default for the rows
     * that exist
     */
    public record Upgrade(String column, String statement) {
    }

    private JdbcSsfSchema() {
    }

    /**
     * The name of the table of the {@link JdbcSsfJtiDedupStore}.
     */
    public static String processedSetTable(String tablePrefix) {
        return validPrefix(tablePrefix) + PROCESSED_SET;
    }

    /**
     * The name of the table of the {@link JdbcSsfTokenRevocationStore}.
     */
    public static String revocationTable(String tablePrefix) {
        return validPrefix(tablePrefix) + REVOCATION;
    }

    /**
     * The name of the table of the {@link JdbcSsfPollAckStore}.
     */
    public static String pollAckTable(String tablePrefix) {
        return validPrefix(tablePrefix) + POLL_ACK;
    }

    private static String validPrefix(String tablePrefix) {
        SsfAssert.isTrue(tablePrefix != null && tablePrefix.matches("[A-Za-z0-9_.]*"),
                "The table prefix may only consist of letters, digits, '_' and '.'");
        return tablePrefix;
    }

    /**
     * The statements that create the table of the {@link JdbcSsfJtiDedupStore}.
     */
    public static List<String> createProcessedSetTable(String tablePrefix) {
        String table = processedSetTable(tablePrefix);
        String name = table.replace('.', '_');
        return List.of("""
                CREATE TABLE %s (
                    ISSUER VARCHAR(255) NOT NULL,
                    JTI VARCHAR(255) NOT NULL,
                    STATE VARCHAR(16) NOT NULL,
                    STATE_CHANGED_AT BIGINT NOT NULL,
                    CONSTRAINT %s_PK PRIMARY KEY (ISSUER, JTI)
                )""".formatted(table, name), "CREATE INDEX %s_IX1 ON %s (STATE_CHANGED_AT)".formatted(name, table));
    }

    /**
     * The columns later releases added to the table of the {@link JdbcSsfJtiDedupStore}:
     * {@code STATE} in 0.3.0, and {@code STATE_CHANGED_AT} in 0.4.0, which is
     * {@code PROCESSED_AT} renamed ({@code RENAME COLUMN}, which H2, PostgreSQL and MySQL
     * 8 support) because it records the claim as well as the completion.
     */
    public static List<Upgrade> processedSetUpgrades(String tablePrefix) {
        String table = processedSetTable(tablePrefix);
        return List.of(
                new Upgrade("STATE", "ALTER TABLE " + table + " ADD STATE VARCHAR(16) DEFAULT 'PROCESSED' NOT NULL"),
                new Upgrade("STATE_CHANGED_AT",
                        "ALTER TABLE " + table + " RENAME COLUMN PROCESSED_AT TO STATE_CHANGED_AT"));
    }

    /**
     * The statements that create the table of the {@link JdbcSsfTokenRevocationStore}.
     */
    public static List<String> createRevocationTable(String tablePrefix) {
        String table = revocationTable(tablePrefix);
        String name = table.replace('.', '_');
        return List.of("""
                CREATE TABLE %s (
                    KIND VARCHAR(16) NOT NULL,
                    ISSUER VARCHAR(255) NOT NULL,
                    ID VARCHAR(255) NOT NULL,
                    REVOKED_AT BIGINT NOT NULL,
                    EXPIRES_AT BIGINT NOT NULL,
                    CONSTRAINT %s_PK PRIMARY KEY (KIND, ISSUER, ID)
                )""".formatted(table, name), "CREATE INDEX %s_IX1 ON %s (EXPIRES_AT)".formatted(name, table));
    }

    /**
     * The statements that create the table of the {@link JdbcSsfPollAckStore}.
     */
    public static List<String> createPollAckTable(String tablePrefix) {
        String table = pollAckTable(tablePrefix);
        String name = table.replace('.', '_');
        String tableDdl = """
                CREATE TABLE %s (
                    ISSUER VARCHAR(255) NOT NULL,
                    JTI VARCHAR(255) NOT NULL,
                    ERROR_CODE VARCHAR(64),
                    ERROR_DESCRIPTION VARCHAR(1024),
                    RECORDED_AT BIGINT NOT NULL,
                    CONSTRAINT %s_PK PRIMARY KEY (ISSUER, JTI)
                )""".formatted(table, name);
        String indexDdl = "CREATE INDEX %s_IX1 ON %s (RECORDED_AT)".formatted(name, table);
        return List.of(tableDdl, indexDdl);
    }

    /**
     * Makes sure a table exists.
     * @param jdbc runs the statements
     * @param table the name of the table
     * @param createStatements the statements that create it
     * @param create whether to create the table if it does not exist
     * @param hint what else the application could do, appended to the message of the
     * exception, may be {@code null}
     * @throws IllegalStateException if the table does not exist and is not to be created
     */
    public static void prepareTable(SsfJdbcOperations jdbc, String table, List<String> createStatements, boolean create,
            String hint) {
        prepareTable(jdbc, table, createStatements, List.of(), create, hint);
    }

    /**
     * Makes sure a table exists and has the columns of this release.
     * @param jdbc runs the statements
     * @param table the name of the table
     * @param createStatements the statements that create it
     * @param upgrades the columns older releases lack and the statements that add them
     * @param create whether to create a missing table, and to add missing columns to an
     * existing one
     * @param hint what else the application could do, appended to the message of the
     * exception, may be {@code null}
     * @throws IllegalStateException if the table does not exist or lacks a column and is
     * not to be changed; the message carries the statements to run
     */
    public static void prepareTable(SsfJdbcOperations jdbc, String table, List<String> createStatements,
            List<Upgrade> upgrades, boolean create, String hint) {
        String orElse = (hint != null && !hint.isBlank()) ? ", " + hint : "";
        if (!jdbc.tableExists(table)) {
            if (!create) {
                throw new IllegalStateException("The table " + table + " of the easyssf receiver does not exist. "
                        + "Create it with the statements in " + SCHEMA_LOCATION + orElse + ".");
            }
            createStatements.forEach(jdbc::execute);
            compareIdentifiersExactly(jdbc, table);
            return;
        }
        List<Upgrade> missing = missingUpgrades(jdbc, table, upgrades);
        if (missing.isEmpty()) {
            if (create) {
                compareIdentifiersExactly(jdbc, table);
            }
            return;
        }
        if (!create) {
            throw new IllegalStateException("The table " + table + " of the easyssf receiver predates this release "
                    + "and lacks the column(s) " + missing.stream().map(Upgrade::column).toList() + ". Run "
                    + missing.stream().map(Upgrade::statement).toList() + " or the migration scripts in "
                    + MIGRATION_LOCATION + orElse + ".");
        }
        for (Upgrade upgrade : missing) {
            try {
                jdbc.execute(upgrade.statement());
            }
            catch (SsfJdbcException ex) {
                // another instance starting at the same time may have added the column
                if (!columnExists(jdbc, table, upgrade.column())) {
                    throw ex;
                }
            }
        }
        compareIdentifiersExactly(jdbc, table);
    }

    /**
     * Where tables may be changed: runs the statements that make the table compare its
     * identifiers exactly, if it does not and the database is one they are known for.
     */
    private static void compareIdentifiersExactly(SsfJdbcOperations jdbc, String table) {
        if (comparesIdentifiersExactly(jdbc, table)) {
            return;
        }
        List<String> statements = exactIdentifierStatements(table, jdbc.databaseProductName());
        if (statements.isEmpty()) {
            throw new IllegalStateException(inexactIdentifiers(table, jdbc.databaseProductName()));
        }
        statements.forEach(jdbc::execute);
    }

    /**
     * The statements that make a table compare its identifiers exactly, for a database
     * that does not by default.
     * @param table the name of a table of the stores, see {@link #processedSetTable},
     * {@link #revocationTable} and {@link #pollAckTable}
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * see {@link SsfJdbcOperations#databaseProductName()}
     * @return the statement that gives the identifier columns the character set
     * {@code utf8mb4}, which keeps all of Unicode, and a collation that compares by code
     * point and does not ignore trailing spaces, and the description of an error in the
     * table of the acknowledgements the same character set; it rebuilds the table: for
     * {@code MySQL} {@code utf8mb4_0900_bin} (MySQL 8.0 or newer), for {@code MariaDB}
     * {@code utf8mb4_nopad_bin} (MariaDB 10.2 or newer); none for any other database. The
     * driver of MySQL reports {@code MySQL} for a MariaDB server as well, which does not
     * know the collation of MySQL: use the driver of MariaDB there
     */
    public static List<String> exactIdentifierStatements(String table, String databaseProductName) {
        String collation = identifierCollation(databaseProductName);
        if (collation == null) {
            return List.of();
        }
        String characters = " CHARACTER SET utf8mb4 COLLATE " + collation;
        String type = "VARCHAR(255)" + characters + " NOT NULL";
        // a table of an installation whose default character set is not Unicode keeps
        // neither a jti outside of it nor a description that quotes one
        String description = table.endsWith(POLL_ACK) ? ", MODIFY ERROR_DESCRIPTION VARCHAR(1024)" + characters : "";
        return List.of("ALTER TABLE %s MODIFY ISSUER %s, MODIFY %s %s%s".formatted(table, type, idColumn(table), type,
                description));
    }

    private static String identifierCollation(String databaseProductName) {
        if (MYSQL.equalsIgnoreCase(databaseProductName)) {
            return "utf8mb4_0900_bin";
        }
        return MARIADB.equalsIgnoreCase(databaseProductName) ? "utf8mb4_nopad_bin" : null;
    }

    /**
     * Fails if a table does not compare its identifiers exactly, see
     * {@link #comparesIdentifiersExactly}.
     * @throws IllegalStateException with what to do about it
     */
    public static void requireExactIdentifiers(SsfJdbcOperations jdbc, String table) {
        if (!comparesIdentifiersExactly(jdbc, table)) {
            throw new IllegalStateException(inexactIdentifiers(table, jdbc.databaseProductName()));
        }
    }

    private static String inexactIdentifiers(String table, String databaseProductName) {
        String problem = "The table " + table + " of the easyssf receiver does not compare the columns ISSUER and "
                + idColumn(table) + " exactly: their collation ignores case, accents, trailing spaces or the "
                + "difference between two ways to write one character, as the default collations of MySQL and "
                + "MariaDB and their utf8mb4_bin do, or their character set is not Unicode. Two identifiers that differ only in that would count as one, "
                + "and a SET would be taken for one that was processed already (RFC 7519, section 4.1.7: a jti is "
                + "case-sensitive). ";
        List<String> statements = exactIdentifierStatements(table, databaseProductName);
        if (!statements.isEmpty()) {
            return problem + "Run " + statements + ", see "
                    + (MYSQL.equalsIgnoreCase(databaseProductName) ? MYSQL_SCHEMA_LOCATION : MARIADB_SCHEMA_LOCATION)
                    + ".";
        }
        return problem + "On MySQL run " + exactIdentifierStatements(table, MYSQL) + ", see " + MYSQL_SCHEMA_LOCATION
                + ", on MariaDB " + MARIADB_SCHEMA_LOCATION + "; on another database give the two columns a "
                + "collation that compares by code point and does not ignore trailing spaces.";
    }

    /**
     * Tells whether a table compares its identifiers exactly, that is whether the
     * collation of the columns {@code ISSUER} and {@code JTI} (or {@code ID}) takes two
     * different texts for different. The default ones of MySQL and MariaDB do not: two
     * SETs whose {@code jti} differ in the case of a letter would share a row, and the
     * second would be skipped as a duplicate and acknowledged without its handlers having
     * run.
     *
     * <p>
     * The answer comes from the table itself, as JDBC does not tell the collation of a
     * column: a row with identifiers nothing else uses is inserted, looked for under
     * identifiers that are other ones, and deleted. Should the process die in between,
     * the row goes like any other after the retention time. The other identifiers differ
     * in what collations are known to ignore:
     * <ul>
     * <li>the case of the letters and an accent, as the default collations of MySQL and
     * MariaDB do,</li>
     * <li>a trailing space, as the collations of MySQL older than 8.0 and all but the
     * {@code nopad} ones of MariaDB do, {@code utf8mb4_bin} among them, and SQL Server in
     * every collation, which the stores can therefore not be used with,</li>
     * <li>the two ways to write a letter with an accent, as one character and as the
     * letter with a combining accent (Unicode Standard Annex #15, canonical equivalence),
     * which every collation that follows the Unicode Collation Algorithm takes for the
     * same, a case-sensitive and accent-sensitive one like {@code utf8mb4_0900_as_cs} as
     * well,</li>
     * <li>a character such a collation may give no weight, U+200B.</li>
     * </ul>
     * A collation that compares by code point and does not pad passes, and it is hard to
     * think of another one that does. Columns whose character set does not keep the
     * identifiers of the probe or cannot compare with them, {@code latin1}, {@code ascii}
     * or {@code utf8mb3} of an old MySQL installation, do not compare exactly either: a
     * {@code jti} is any Unicode text, and the probe holds a character outside of the
     * Basic Multilingual Plane for that. A statement that fails for another reason fails
     * the probe.
     * @param table the name of a table of the stores, which exists and has the columns of
     * this release
     * @throws SsfJdbcException if a statement fails
     */
    public static boolean comparesIdentifiersExactly(SsfJdbcOperations jdbc, String table) {
        String id = idColumn(table);
        String unique = UUID.randomUUID().toString();
        // with an accent, written as one character, and a character outside of the
        // Basic Multilingual Plane, which utf8mb3 of MySQL and MariaDB does not keep
        String tail = "-\uD83D\uDD11-" + unique;
        String probe = "easyssf-prob\u00e9" + tail;
        List<String> others = List.of(probe.toUpperCase(Locale.ROOT), "easyssf-probe" + tail,
                "easyssf-probe\u0301" + tail, probe + " ", "easyssf-\u200Bprob\u00e9" + tail);
        try {
            insertProbe(jdbc, table, probe);
        }
        catch (SsfJdbcException ex) {
            if (isAboutCharacters(ex)) {
                // a character set that does not keep the probe
                return false;
            }
            throw ex;
        }
        try {
            String count = "SELECT COUNT(*) FROM " + table + " WHERE ";
            int found = jdbc.query(count + "ISSUER = ? AND " + id + " = ?", (row) -> row.getInt(1), probe, probe)
                .get(0);
            if (found != 1) {
                throw new IllegalStateException("Could not tell how the table " + table
                        + " of the easyssf receiver compares identifiers: the row inserted to find out is gone");
            }
            String in = " IN (" + String.join(", ", Collections.nCopies(others.size(), "?")) + ")";
            List<Object> arguments = new ArrayList<>();
            arguments.add(probe);
            arguments.addAll(others);
            arguments.addAll(others);
            arguments.add(probe);
            int confused;
            try {
                confused = jdbc
                    .query(count + "(ISSUER = ? AND " + id + in + ") OR (ISSUER" + in + " AND " + id + " = ?)",
                            (row) -> row.getInt(1), arguments.toArray())
                    .get(0);
            }
            catch (SsfJdbcException ex) {
                if (isAboutCharacters(ex)) {
                    // identifiers the columns cannot be compared with: MySQL and MariaDB
                    // report an illegal mix of collations for a column in latin1
                    return false;
                }
                throw ex;
            }
            return confused == 0;
        }
        finally {
            jdbc.update("DELETE FROM " + table + " WHERE ISSUER = ? AND " + id + " = ?", probe, probe);
        }
    }

    /**
     * Whether a statement of the probe failed for the characters it holds and not for
     * another reason, a timeout or a lost connection, which must not be taken for a table
     * to change: SQLSTATE class 22, a data exception (ISO/IEC 9075-2, PostgreSQL reports
     * 22P05 and 22021), or the errors of MySQL and MariaDB, which come with the general
     * HY000: 1267, 1270 and 1271 (illegal mix of collations), 1300 (invalid character
     * string) and 1366 (incorrect string value).
     */
    private static boolean isAboutCharacters(SsfJdbcException failure) {
        if (failure.getSqlState() != null && failure.getSqlState().startsWith("22")) {
            return true;
        }
        for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("22")) {
                return true;
            }
            if (cause instanceof SQLException sql
                    && List.of(1267, 1270, 1271, 1300, 1366).contains(sql.getErrorCode())) {
                return true;
            }
        }
        return false;
    }

    private static void insertProbe(SsfJdbcOperations jdbc, String table, String probe) {
        long now = System.currentTimeMillis();
        if (table.endsWith(PROCESSED_SET)) {
            jdbc.update(
                    "INSERT INTO " + table + " (ISSUER, JTI, STATE, STATE_CHANGED_AT) VALUES (?, ?, 'PROCESSED', ?)",
                    probe, probe, now);
        }
        else if (table.endsWith(REVOCATION)) {
            jdbc.update(
                    "INSERT INTO " + table + " (KIND, ISSUER, ID, REVOKED_AT, EXPIRES_AT) VALUES ('PROBE', ?, ?, ?, ?)",
                    probe, probe, now, now + 60_000);
        }
        else {
            jdbc.update("INSERT INTO " + table + " (ISSUER, JTI, RECORDED_AT) VALUES (?, ?, ?)", probe, probe, now);
        }
    }

    /**
     * @return the column that holds the identifier next to the issuer
     */
    private static String idColumn(String table) {
        SsfAssert.isTrue(
                table != null
                        && (table.endsWith(PROCESSED_SET) || table.endsWith(REVOCATION) || table.endsWith(POLL_ACK)),
                "Not a table of the easyssf receiver: " + table);
        return table.endsWith(REVOCATION) ? "ID" : "JTI";
    }

    /**
     * @return the upgrades whose column the existing table lacks
     */
    public static List<Upgrade> missingUpgrades(SsfJdbcOperations jdbc, String table, List<Upgrade> upgrades) {
        return upgrades.stream().filter((upgrade) -> !columnExists(jdbc, table, upgrade.column())).toList();
    }

    private static boolean columnExists(SsfJdbcOperations jdbc, String table, String column) {
        try {
            jdbc.query("SELECT " + column + " FROM " + table + " WHERE 1 = 0", (row) -> row.getString(1));
            return true;
        }
        catch (SsfJdbcException ex) {
            return false;
        }
    }

}
