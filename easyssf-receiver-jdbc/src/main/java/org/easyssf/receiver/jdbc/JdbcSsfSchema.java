package org.easyssf.receiver.jdbc;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.easyssf.core.jdbc.SsfJdbcException;
import org.easyssf.core.jdbc.SsfJdbcMigrator;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcScripts;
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
     * Where the migration scripts are, named for Flyway and plain SQL for any other tool.
     * {@code V1__baseline.sql} is the schema of release 0.9.0, where the schema got its
     * versions, and every change since is a numbered script, with a variant for a
     * database where its SQL differs ({@code V2__exact_identifiers.mysql.sql});
     * {@link #migrate} applies them. The scripts named by a release
     * ({@code V0_1_0__...sql} to {@code V0_4_0__...sql}) are the way from the first
     * release to that baseline.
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

    /**
     * The schema for Oracle Database, in place of {@link #SCHEMA_LOCATION}.
     */
    public static final String ORACLE_SCHEMA_LOCATION = "classpath:org/easyssf/receiver/jdbc/schema-oracle.sql";

    /**
     * The schema for Microsoft SQL Server, in place of {@link #SCHEMA_LOCATION}.
     */
    public static final String SQLSERVER_SCHEMA_LOCATION = "classpath:org/easyssf/receiver/jdbc/schema-sqlserver.sql";

    private static final String PROCESSED_SET = "PROCESSED_SET";

    private static final String REVOCATION = "REVOCATION";

    private static final String POLL_ACK = "POLL_ACK";

    /**
     * What the rows of the receiver are marked with in the version table.
     */
    public static final String COMPONENT = SsfJdbcMigrator.RECEIVER;

    private static final String SCHEMA_VERSION = "SCHEMA_VERSION";

    /**
     * The migrations in their order, by the name of their script without the suffix. A
     * new one is added at the end and never changed after its release.
     */
    private static final List<String> MIGRATIONS = List.of("V1__baseline", "V2__exact_identifiers");

    private static final String MYSQL = "MySQL";

    private static final String MARIADB = "MariaDB";

    private static final String POSTGRESQL = "PostgreSQL";

    private static final String ORACLE = "Oracle";

    static final String SQLSERVER = "Microsoft SQL Server";

    /**
     * A column a current table has and the statement that adds it to a table of an older
     * release.
     *
     * @param column the name of the column
     * @param statement the {@code ALTER TABLE} that adds it, with a default for the rows
     * that exist
     */
    public record Upgrade(
            String column,
            String statement
    ) {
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

    /**
     * The name of the table that says which migrations a database has seen. The rows of
     * the receiver in it are the ones of the component {@value #COMPONENT}: a transmitter
     * in the same database, under the same prefix, has its own rows there, and neither
     * applies a migration of the other.
     */
    public static String schemaVersionTable(String tablePrefix) {
        return validPrefix(tablePrefix) + SCHEMA_VERSION;
    }

    /**
     * The migrations of this release in their order, read from the scripts under
     * {@link #MIGRATION_LOCATION}.
     * <ol>
     * <li>The tables as release 0.9.0 has them.</li>
     * <li>The identifiers are compared exactly: the statements of
     * {@link #exactIdentifierStatements} for MySQL and MariaDB, which rebuild the tables;
     * nothing for a database that compares exactly by default.</li>
     * </ol>
     * A migration is never changed once it is released: what changes later is one more.
     * @param tablePrefix the prefix of the table names
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * which chooses the statements where they differ; may be {@code null}
     */
    public static List<SsfJdbcMigrator.Migration> migrations(String tablePrefix, String databaseProductName) {
        // refuses a prefix that is no part of a name
        tables(tablePrefix);
        return SsfJdbcScripts.migrations(MIGRATIONS, databaseProductName, JdbcSsfSchema::script,
                (statement) -> SsfJdbcScripts.prefixed(statement, DEFAULT_TABLE_PREFIX, tablePrefix));
    }

    /**
     * @return the text of a migration script, {@code null} if there is none
     */
    private static String script(String name) {
        // through the class: the script is in a package of the module, which a class
        // loader does not hand out
        try (InputStream stream = JdbcSsfSchema.class.getResourceAsStream("migration/" + name)) {
            return (stream != null) ? new String(stream.readAllBytes(), StandardCharsets.UTF_8) : null;
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static List<String> tables(String tablePrefix) {
        return List.of(processedSetTable(tablePrefix), revocationTable(tablePrefix), pollAckTable(tablePrefix));
    }

    /**
     * Brings the tables of the stores to the schema of this release: creates them in a
     * database that is new, and applies the migrations a database has not seen. Safe to
     * call from every node on every start; of several that call it at once, one does the
     * work, see {@link SsfJdbcMigrator}.
     *
     * <p>
     * Tables that are there without rows of the receiver in the version table are from a
     * release before the schema had versions. They are brought to where release 0.9.0
     * left them, which is version 1: a table that is missing is created and a column an
     * older release lacks is added, as {@link #prepareTable} does. What came after that
     * is applied as for any other database. On MySQL and MariaDB that is the migration
     * that makes the tables compare identifiers exactly: it rebuilds them, which takes as
     * long as they are large, and fails on a table whose rows are the same once they are
     * compared exactly.
     * @param jdbc runs the statements
     * @param tablePrefix the prefix of the table names
     * @return the migrations that were applied by this call
     * @throws SsfJdbcException if a migration fails or one that was started has not
     * finished
     */
    public static List<SsfJdbcMigrator.Migration> migrate(SsfJdbcOperations jdbc, String tablePrefix) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        List<SsfJdbcMigrator.Migration> migrations = migrations(tablePrefix, jdbc.databaseProductName());
        SsfJdbcMigrator migrator = new SsfJdbcMigrator(jdbc, schemaVersionTable(tablePrefix), COMPONENT);
        // decided by the node that applies version 1 and by no other: one that looked
        // before would take the tables another node is just creating for old ones
        return migrator.migrate(migrations, (migration) -> {
            if (migration.version() != 1 || tables(tablePrefix).stream().noneMatch(jdbc::tableExists)) {
                return false;
            }
            String database = jdbc.databaseProductName();
            prepareTable(jdbc, processedSetTable(tablePrefix), createProcessedSetTable(tablePrefix, database),
                    processedSetUpgrades(tablePrefix), true, null);
            prepareTable(jdbc, revocationTable(tablePrefix), createRevocationTable(tablePrefix, database), true, null);
            prepareTable(jdbc, pollAckTable(tablePrefix), createPollAckTable(tablePrefix, database), true, null);
            return true;
        });
    }

    /**
     * Says whether the tables are at the schema of this release, without changing
     * anything: for an installation that applies the scripts by other means.
     * @return what is wrong, in a sentence; {@code null} if nothing is, and also if the
     * version table has no row of the receiver, as a migration tool keeps the versions in
     * a table of its own
     */
    public static String mismatch(SsfJdbcOperations jdbc, String tablePrefix) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfJdbcMigrator migrator = new SsfJdbcMigrator(jdbc, schemaVersionTable(tablePrefix), COMPONENT);
        if (!migrator.started()) {
            return null;
        }
        return migrator.mismatch(migrations(tablePrefix, jdbc.databaseProductName()));
    }

    /**
     * @return where the schema for a database is: the one of its own for Oracle Database
     * and Microsoft SQL Server, {@link #SCHEMA_LOCATION} for any other
     */
    public static String schemaLocation(String databaseProductName) {
        if (ORACLE.equalsIgnoreCase(databaseProductName)) {
            return ORACLE_SCHEMA_LOCATION;
        }
        return SQLSERVER.equalsIgnoreCase(databaseProductName) ? SQLSERVER_SCHEMA_LOCATION : SCHEMA_LOCATION;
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
        return createProcessedSetTable(tablePrefix, null);
    }

    /**
     * The same for a database: with the types of Oracle Database and of Microsoft SQL
     * Server where it is one of them, see {@link #forDatabase}.
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * may be {@code null}
     */
    public static List<String> createProcessedSetTable(String tablePrefix, String databaseProductName) {
        String table = processedSetTable(tablePrefix);
        String name = table.replace('.', '_');
        return forDatabase(List.of("""
                CREATE TABLE %s (
                    ISSUER VARCHAR(255) NOT NULL,
                    JTI VARCHAR(255) NOT NULL,
                    STATE VARCHAR(16) NOT NULL,
                    STATE_CHANGED_AT BIGINT NOT NULL,
                    CONSTRAINT %s_PK PRIMARY KEY (ISSUER, JTI)
                )""".formatted(table, name), "CREATE INDEX %s_IX1 ON %s (STATE_CHANGED_AT)".formatted(name, table)),
                databaseProductName);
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
        return createRevocationTable(tablePrefix, null);
    }

    /**
     * The same for a database: with the types of Oracle Database and of Microsoft SQL
     * Server where it is one of them, see {@link #forDatabase}.
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * may be {@code null}
     */
    public static List<String> createRevocationTable(String tablePrefix, String databaseProductName) {
        String table = revocationTable(tablePrefix);
        String name = table.replace('.', '_');
        return forDatabase(List.of("""
                CREATE TABLE %s (
                    KIND VARCHAR(16) NOT NULL,
                    ISSUER VARCHAR(255) NOT NULL,
                    ID VARCHAR(255) NOT NULL,
                    REVOKED_AT BIGINT NOT NULL,
                    EXPIRES_AT BIGINT NOT NULL,
                    CONSTRAINT %s_PK PRIMARY KEY (KIND, ISSUER, ID)
                )""".formatted(table, name), "CREATE INDEX %s_IX1 ON %s (EXPIRES_AT)".formatted(name, table)),
                databaseProductName);
    }

    /**
     * The statements that create the table of the {@link JdbcSsfPollAckStore}.
     */
    public static List<String> createPollAckTable(String tablePrefix) {
        return createPollAckTable(tablePrefix, null);
    }

    /**
     * The same for a database: with the types of Oracle Database and of Microsoft SQL
     * Server where it is one of them, see {@link #forDatabase}.
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * may be {@code null}
     */
    public static List<String> createPollAckTable(String tablePrefix, String databaseProductName) {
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
        return forDatabase(List.of(tableDdl, indexDdl), databaseProductName);
    }

    /**
     * The statements that create a table, with the types of a database that has others
     * than the ones the statements are written with.
     * <ul>
     * <li>Oracle Database: {@code VARCHAR2} with its length in characters, as a
     * {@code VARCHAR2} counts bytes otherwise, and {@code NUMBER(19)} for a
     * {@code BIGINT}. It compares a {@code VARCHAR2} exactly.</li>
     * <li>Microsoft SQL Server: {@code NVARCHAR}, which keeps all of Unicode. The
     * identifiers have a binary collation, as the default one takes {@code A} for
     * {@code a}, and a character more, for what {@link JdbcSsfIdentifiers} puts behind
     * each so that trailing spaces count. The primary key is not clustered: a clustered
     * one may be 900 bytes long, which two identifiers exceed.</li>
     * </ul>
     */
    static List<String> forDatabase(List<String> statements, String databaseProductName) {
        if (ORACLE.equalsIgnoreCase(databaseProductName)) {
            return statements.stream()
                .map((statement) -> statement.replaceAll("VARCHAR\\((\\d+)\\)", "VARCHAR2($1 CHAR)")
                    .replace("BIGINT", "NUMBER(19)"))
                .toList();
        }
        if (SQLSERVER.equalsIgnoreCase(databaseProductName)) {
            return statements.stream()
                .map((statement) -> statement
                    .replaceAll("\\b(ISSUER|JTI|ID) VARCHAR\\(255\\)",
                            "$1 NVARCHAR(256) COLLATE Latin1_General_100_BIN2")
                    .replaceAll("(?<!N)VARCHAR\\((\\d+)\\)", "NVARCHAR($1)")
                    .replace("PRIMARY KEY (", "PRIMARY KEY NONCLUSTERED ("))
                .toList();
        }
        return statements;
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
     * Makes sure a table exists and has the columns of this release. A table it creates
     * gets the statements of {@link #exactIdentifierStatements} as well; one that exists
     * is not rebuilt, the store reports it, see {@link #requireExactIdentifiers}.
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
                        + "Create it with the statements in " + schemaLocation(jdbc.databaseProductName()) + orElse
                        + ".");
            }
            createStatements.forEach(jdbc::execute);
            exactIdentifierStatements(table, jdbc.databaseProductName()).forEach(jdbc::execute);
            return;
        }
        List<Upgrade> missing = missingUpgrades(jdbc, table, upgrades);
        if (missing.isEmpty()) {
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
     * Checks a store at construction time. Only a new table gets database-specific DDL
     * during setup. An existing installation can schedule a table rebuild separately.
     * @throws IllegalStateException if the table treats distinct identifiers as equal
     * @throws SsfJdbcException if the probe fails, including on an unsupported character
     * set
     */
    public static void requireExactIdentifiers(SsfJdbcOperations jdbc, String table) {
        try {
            if (comparesIdentifiersExactly(jdbc, table)) {
                return;
            }
        }
        catch (SsfJdbcException ex) {
            throw new SsfJdbcException(
                    "Could not check Unicode support in " + table + ". " + ex.getMessage()
                            + " For character set errors see " + exactSchemaLocations(jdbc.databaseProductName()) + ".",
                    ex.getSqlState(), ex);
        }
        // the statements for this table, which the scripts hold for the default prefix
        List<String> statements = exactIdentifierStatements(table, jdbc.databaseProductName());
        throw new IllegalStateException("The table " + table + " must compare ISSUER and " + idColumn(table)
                + " exactly, including case, accents and trailing spaces. "
                + (statements.isEmpty() ? "" : "Run: " + String.join("; ", statements) + "; ") + "See "
                + exactSchemaLocations(jdbc.databaseProductName()) + ".");
    }

    /**
     * Where the columns are as they have to be: in the schema of the database for Oracle
     * Database and Microsoft SQL Server, in the scripts for MySQL and MariaDB for any
     * other, where a collation is what makes a table compare inexactly.
     */
    private static String exactSchemaLocations(String databaseProductName) {
        if (ORACLE.equalsIgnoreCase(databaseProductName) || SQLSERVER.equalsIgnoreCase(databaseProductName)) {
            return schemaLocation(databaseProductName);
        }
        return MYSQL_SCHEMA_LOCATION + " or " + MARIADB_SCHEMA_LOCATION;
    }

    /**
     * Inserts a temporary row to check how the database compares both keys. A jti is
     * case-sensitive (RFC 7519, section 4.1.7). Check accents, canonical equivalence,
     * trailing spaces and zero-width spaces as well. The probe includes a supplementary
     * character to check that the columns can store it, including the error description.
     * @return whether the database distinguishes the probe from every variant
     * @throws SsfJdbcException if the probe cannot be stored or queried
     */
    public static boolean comparesIdentifiersExactly(SsfJdbcOperations jdbc, String table) {
        // as the stores write them: on Microsoft SQL Server with what makes trailing
        // spaces count
        JdbcSsfIdentifiers identifiers = JdbcSsfIdentifiers.of(jdbc.databaseProductName());
        String id = idColumn(table);
        String unique = UUID.randomUUID().toString();
        // with an accent, written as one character, and a character outside of the
        // Basic Multilingual Plane, which utf8mb3 of MySQL and MariaDB does not keep
        String tail = "-\uD83D\uDD11-" + unique;
        String probe = identifiers.stored("easyssf-prob\u00e9" + tail);
        List<String> others = probeVariants(tail).stream().map(identifiers::stored).toList();
        insertProbe(jdbc, table, probe);
        try {
            String count = "SELECT COUNT(*) FROM " + table + " WHERE ";
            int found = jdbc.query(count + "ISSUER = ? AND " + id + " = ?", (row) -> row.getInt(1), probe, probe)
                .getFirst();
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
            return jdbc
                .query(count + "(ISSUER = ? AND " + id + in + ") OR (ISSUER" + in + " AND " + id + " = ?)",
                        (row) -> row.getInt(1), arguments.toArray())
                .getFirst() == 0;
        }
        finally {
            jdbc.update("DELETE FROM " + table + " WHERE ISSUER = ? AND " + id + " = ?", probe, probe);
        }
    }

    /**
     * The most characters the columns ISSUER, JTI and ID keep.
     */
    static final int MAX_IDENTIFIER_LENGTH = 255;

    /**
     * Refuses an issuer, or what a poller is known by in its place, that the column
     * ISSUER cannot keep, and says so: the database would refuse the row with an error
     * that names neither the limit nor the table, or keep the start of it only, as MySQL
     * does outside of its strict mode, which would be the issuer of another row.
     * <p>
     * PostgreSQL, MySQL and MariaDB count a character outside of the Basic Multilingual
     * Plane as one for a {@code VARCHAR}, which Java has as two: an issuer of
     * {@value #MAX_IDENTIFIER_LENGTH} characters with such a character is kept by them
     * and not refused. Any other database, H2 for instance, counts as Java does as far as
     * this class knows, and is asked which it is only for an issuer between the two
     * counts.
     * <p>
     * The message does not quote the issuer: for a poller it may be its poll endpoint, a
     * URL that may hold a secret in its query, and the message is logged and kept as the
     * last error of the poller. That is why an issuer is not left to a database to refuse
     * either: H2 quotes the value in its error.
     * <p>
     * The stores ask this with every access and offer it as
     * {@code requireStorableIssuer(issuer)}, which an integration calls when it starts.
     * @param jdbc says which database it is
     * @param issuer the issuer of a transmitter, or the name or poll endpoint a poller
     * keeps its acknowledgements under
     * @param table the table it is to be kept in
     * @return the issuer
     * @throws IllegalArgumentException if it has more than
     * {@value #MAX_IDENTIFIER_LENGTH} characters as the database counts them
     */
    public static String requireStorableIssuer(SsfJdbcOperations jdbc, String issuer, String table) {
        if (issuer == null || issuer.length() <= MAX_IDENTIFIER_LENGTH) {
            return issuer;
        }
        int characters = issuer.codePointCount(0, issuer.length());
        if (characters <= MAX_IDENTIFIER_LENGTH && countsCharacters(jdbc.databaseProductName())) {
            return issuer;
        }
        throw new IllegalArgumentException("An issuer of " + characters + " characters"
                + ((characters != issuer.length()) ? ", " + issuer.length() + " as Java counts them," : "")
                + " cannot be kept in the table " + table + ", which keeps " + MAX_IDENTIFIER_LENGTH
                + ": a transmitter with such an issuer, or a poller that is known by such a poll endpoint, "
                + "cannot use the JDBC stores of the receiver");
    }

    /**
     * Whether a database counts the length of a {@code VARCHAR} in characters, and not in
     * the units of UTF-16 Java has them in.
     */
    private static boolean countsCharacters(String databaseProductName) {
        return POSTGRESQL.equalsIgnoreCase(databaseProductName) || MYSQL.equalsIgnoreCase(databaseProductName)
                || MARIADB.equalsIgnoreCase(databaseProductName) || ORACLE.equalsIgnoreCase(databaseProductName);
    }

    /**
     * What a database that compares exactly tells from the probe
     * {@code easyssf-prob\u00e9} with the given tail: the probe in upper case; in upper
     * case but for the accented letter, as a collation that folds the case of ASCII
     * letters only takes it, NOCASE of SQLite for instance, which the first variant alone
     * does not find; with only that letter in upper case; without the accent; with the
     * accent as a character of its own; with a trailing space; and with a zero-width
     * space.
     */
    static List<String> probeVariants(String tail) {
        String probe = "easyssf-prob\u00e9" + tail;
        return List.of(probe.toUpperCase(Locale.ROOT), "EASYSSF-PROB\u00e9" + tail, "easyssf-prob\u00c9" + tail,
                "easyssf-probe" + tail, "easyssf-probe\u0301" + tail, probe + " ", "easyssf-\u200Bprob\u00e9" + tail);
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
            jdbc.update("INSERT INTO " + table + " (ISSUER, JTI, ERROR_CODE, ERROR_DESCRIPTION, RECORDED_AT) "
                    + "VALUES (?, ?, 'invalid_request', ?, ?)", probe, probe, probe, now);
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
