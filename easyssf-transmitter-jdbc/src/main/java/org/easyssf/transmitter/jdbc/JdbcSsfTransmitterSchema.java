package org.easyssf.transmitter.jdbc;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.easyssf.core.jdbc.SsfJdbcMigrator;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcScripts;
import org.easyssf.core.support.SsfAssert;

/**
 * The tables of the JDBC stores of the transmitter. Their definition is a script on the
 * class path: {@value #SCHEMA_RESOURCE} for PostgreSQL, MySQL, MariaDB and H2 alike,
 * {@value #ORACLE_SCHEMA_RESOURCE} for Oracle Database and
 * {@value #SQLSERVER_SCHEMA_RESOURCE} for Microsoft SQL Server, whose types have other
 * names. An installation that manages its schema with a migration tool takes the script
 * from there.
 *
 * <p>
 * The schema has versions. What changed from one to the next is a numbered script under
 * {@value #MIGRATION_RESOURCES}, named as Flyway names its scripts
 * ({@code V2__what_it_does.sql}), with a variant for a database where its SQL differs
 * ({@code V2__what_it_does.oracle.sql}), and with a line {@code -- patience: PT30M} if it
 * takes longer than the nodes that wait for it would wait, an index on a large table for
 * instance. {@link #migrate} applies the ones a database has not seen, and notes them in
 * the table {@code SCHEMA_VERSION}; the full scripts above are what all of them lead to,
 * for a database that is new.
 */
public final class JdbcSsfTransmitterSchema {

    /**
     * The prefix of the table names, the same as for the tables of the receiver.
     */
    public static final String DEFAULT_TABLE_PREFIX = "EASYSSF_";

    /**
     * Where the script is, as a resource of the class path.
     */
    public static final String SCHEMA_RESOURCE = "org/easyssf/transmitter/jdbc/schema.sql";

    private static final Pattern TABLE_PREFIX = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,29}");

    /**
     * Where the script for Oracle Database is.
     */
    public static final String ORACLE_SCHEMA_RESOURCE = "org/easyssf/transmitter/jdbc/schema-oracle.sql";

    /**
     * Where the script for Microsoft SQL Server is.
     */
    public static final String SQLSERVER_SCHEMA_RESOURCE = "org/easyssf/transmitter/jdbc/schema-sqlserver.sql";

    /**
     * Where the numbered migration scripts are, as resources of the class path.
     */
    public static final String MIGRATION_RESOURCES = "org/easyssf/transmitter/jdbc/migration/";

    /**
     * The migrations in their order, by the name of their script without the suffix. A
     * new one is added at the end and never changed after its release.
     */
    private static final List<String> MIGRATIONS = List.of("V1__baseline", "V2__stream_generation",
            "V3__outbox_settled_index", "V4__outbox_issuer_index");

    /**
     * What the rows of the transmitter are marked with in the version table.
     */
    public static final String COMPONENT = SsfJdbcMigrator.TRANSMITTER;

    private JdbcSsfTransmitterSchema() {
    }

    /**
     * @return the names of the tables of the transmitter, without the version table
     */
    public static List<String> tables(String tablePrefix) {
        return List.of(outboxTable(tablePrefix), lockTable(tablePrefix), streamTable(tablePrefix),
                streamSubjectTable(tablePrefix), receiverTable(tablePrefix));
    }

    /**
     * The tables of the transmitter that are not there, for an application that does not
     * have them created on startup and refuses to start without them.
     * @return the names of the missing tables, empty if all are there
     */
    public static List<String> missingTables(SsfJdbcOperations jdbc, String tablePrefix) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        return tables(tablePrefix).stream().filter((table) -> !jdbc.tableExists(table)).toList();
    }

    /**
     * Has the tables of the transmitter in place before its stores are used: created and
     * brought to the schema of this release, or required to be there and at that schema.
     * What an integration does when it starts, with the setting of its configuration that
     * says which of the two.
     * @param createTables whether the tables are created and migrated here,
     * {@link #migrate}; otherwise they have to be there, {@link #missingTables}, and
     * where the library brought them to a version, at the one of this release,
     * {@link #mismatch}. An installation with a migration tool of its own has no version
     * table and is trusted
     * @return the migrations that were applied, empty if none was
     * @throws IllegalStateException if the tables are not created here and one is missing
     * or they are behind; the message names the script to apply, and an integration adds
     * the name of its setting
     */
    public static List<SsfJdbcMigrator.Migration> prepare(SsfJdbcOperations jdbc, String tablePrefix,
            boolean createTables) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        if (createTables) {
            return migrate(jdbc, tablePrefix);
        }
        List<String> missing = missingTables(jdbc, tablePrefix);
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "The table " + missing.getFirst() + " of the SSF transmitter is missing: create it with the script "
                            + schemaResource(jdbc.databaseProductName()));
        }
        String mismatch = mismatch(jdbc, tablePrefix);
        if (mismatch != null) {
            throw new IllegalStateException("The tables of the SSF transmitter are not at the schema of this "
                    + "release: " + mismatch + ". Apply the scripts under " + MIGRATION_RESOURCES);
        }
        return List.of();
    }

    public static String outboxTable(String tablePrefix) {
        return validPrefix(tablePrefix) + "OUTBOX";
    }

    public static String lockTable(String tablePrefix) {
        return validPrefix(tablePrefix) + "LOCK";
    }

    public static String streamTable(String tablePrefix) {
        return validPrefix(tablePrefix) + "STREAM";
    }

    public static String streamSubjectTable(String tablePrefix) {
        return validPrefix(tablePrefix) + "STREAM_SUBJECT";
    }

    public static String receiverTable(String tablePrefix) {
        return validPrefix(tablePrefix) + "RECEIVER";
    }

    /**
     * The name of the table that says which migrations a database has seen. The rows of
     * the transmitter in it are the ones of the component {@value #COMPONENT}: a receiver
     * in the same database, under the same prefix, has its own rows there, and neither
     * applies a migration of the other.
     */
    public static String schemaVersionTable(String tablePrefix) {
        return validPrefix(tablePrefix) + "SCHEMA_VERSION";
    }

    private static String validPrefix(String tablePrefix) {
        // the prefix becomes part of the SQL: letters, digits and underscores only
        SsfAssert.isTrue(tablePrefix != null && TABLE_PREFIX.matcher(tablePrefix).matches(),
                "tablePrefix has to be up to 30 letters, digits and underscores, starting with a letter");
        return tablePrefix;
    }

    /**
     * @param tablePrefix the prefix of the table names
     * @return the statements of the script, with that prefix
     */
    public static List<String> statements(String tablePrefix) {
        return statements(tablePrefix, null);
    }

    /**
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * see {@link SsfJdbcOperations#databaseProductName()}; may be {@code null}
     * @return where the script for that database is, as a resource of the class path
     */
    public static String schemaResource(String databaseProductName) {
        String name = (databaseProductName != null) ? databaseProductName.toLowerCase(Locale.ROOT) : "";
        if (name.contains("oracle")) {
            return ORACLE_SCHEMA_RESOURCE;
        }
        if (name.contains("sql server")) {
            return SQLSERVER_SCHEMA_RESOURCE;
        }
        return SCHEMA_RESOURCE;
    }

    /**
     * @param tablePrefix the prefix of the table names
     * @param databaseProductName the name of the database, which chooses the script
     * @return the statements of the script for that database, with that prefix
     */
    public static List<String> statements(String tablePrefix, String databaseProductName) {
        validPrefix(tablePrefix);
        String location = schemaResource(databaseProductName);
        return statementsOf(read(location.substring(location.lastIndexOf('/') + 1)), location, tablePrefix);
    }

    /**
     * @param tablePrefix the prefix of the table names
     * @param databaseProductName the name of the database, which chooses the variant of a
     * script where there is one; may be {@code null}
     * @return the migrations of this release in their order, with that prefix
     */
    public static List<SsfJdbcMigrator.Migration> migrations(String tablePrefix, String databaseProductName) {
        validPrefix(tablePrefix);
        return SsfJdbcScripts.migrations(MIGRATIONS, databaseProductName, (script) -> read("migration/" + script),
                (statement) -> SsfJdbcScripts.prefixed(statement, DEFAULT_TABLE_PREFIX, tablePrefix));
    }

    /**
     * @return the text of a script next to this class, {@code null} if there is none
     */
    private static String read(String resource) {
        // through the class: the script is in a package of the module, which a class
        // loader does not hand out
        try (InputStream stream = JdbcSsfTransmitterSchema.class.getResourceAsStream(resource)) {
            return (stream != null) ? new String(stream.readAllBytes(), StandardCharsets.UTF_8) : null;
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static List<String> statementsOf(String script, String location, String tablePrefix) {
        SsfAssert.notNull(script, "the script is missing: " + location);
        return SsfJdbcScripts.statements(script)
            .stream()
            .map((statement) -> SsfJdbcScripts.prefixed(statement, DEFAULT_TABLE_PREFIX, tablePrefix))
            .toList();
    }

    /**
     * Brings the tables to the schema of this release: creates them in a database that is
     * new, and applies the migrations a database has not seen. Safe to call from every
     * node on every start; of several that call it at once, one does the work.
     *
     * <p>
     * Tables that are there without a version table are taken to be at version 1, the
     * schema as it was when it got its versions.
     * @param jdbc runs the statements
     * @param tablePrefix the prefix of the table names
     * @return the migrations that were applied by this call
     * @throws org.easyssf.core.jdbc.SsfJdbcException if a migration fails or one that was
     * started has not finished, see {@link SsfJdbcMigrator}
     */
    public static List<SsfJdbcMigrator.Migration> migrate(SsfJdbcOperations jdbc, String tablePrefix) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        List<SsfJdbcMigrator.Migration> migrations = migrations(tablePrefix, jdbc.databaseProductName());
        SsfJdbcMigrator migrator = new SsfJdbcMigrator(jdbc, schemaVersionTable(tablePrefix), COMPONENT);
        // decided by the node that applies version 1 and by no other: one that looked
        // before would take the tables another node is just creating for old ones
        return migrator.migrate(migrations,
                (migration) -> migration.version() == 1 && jdbc.tableExists(outboxTable(tablePrefix)));
    }

    /**
     * Says whether the tables are at the schema of this release, without changing
     * anything: for an installation that applies the scripts by other means.
     * @return what is wrong, in a sentence; {@code null} if nothing is, and also if there
     * is no version table at all, as a migration tool keeps one of its own
     */
    public static String mismatch(SsfJdbcOperations jdbc, String tablePrefix) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfJdbcMigrator migrator = new SsfJdbcMigrator(jdbc, schemaVersionTable(tablePrefix), COMPONENT);
        if (!migrator.started()) {
            return null;
        }
        return migrator.mismatch(migrations(tablePrefix, jdbc.databaseProductName()));
    }

}
