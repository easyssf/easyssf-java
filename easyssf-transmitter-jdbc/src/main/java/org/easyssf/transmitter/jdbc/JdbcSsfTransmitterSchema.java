package org.easyssf.transmitter.jdbc;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.easyssf.core.jdbc.SsfJdbcMigrator;
import org.easyssf.core.jdbc.SsfJdbcOperations;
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
    private static final List<String> MIGRATIONS = List.of("V1__baseline");

    /**
     * What the rows of the transmitter are marked with in the version table.
     */
    public static final String COMPONENT = SsfJdbcMigrator.TRANSMITTER;

    /**
     * The line of a script that says how long other nodes wait for it, as an ISO-8601
     * duration: {@code -- patience: PT30M}.
     */
    private static final Pattern PATIENCE = Pattern.compile("(?m)^--\\s*patience:\\s*(\\S+)\\s*$");

    private static final Pattern MIGRATION = Pattern.compile("V(\\d+)__(\\w+)");

    private JdbcSsfTransmitterSchema() {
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
        String database = database(databaseProductName);
        List<SsfJdbcMigrator.Migration> migrations = new ArrayList<>();
        for (String name : MIGRATIONS) {
            Matcher parts = MIGRATION.matcher(name);
            SsfAssert.isTrue(parts.matches(), "not the name of a migration: " + name);
            // the script for this database, or the one for all
            String script = read("migration/" + name + "." + database + ".sql");
            if (script == null) {
                script = read("migration/" + name + ".sql");
            }
            SsfAssert.notNull(script, "the script is missing: " + MIGRATION_RESOURCES + name);
            // a script that takes long says how long the other nodes wait for it
            Matcher patience = PATIENCE.matcher(script);
            migrations.add(new SsfJdbcMigrator.Migration(Integer.parseInt(parts.group(1)),
                    parts.group(2).replace('_', ' '), statementsOf(script, MIGRATION_RESOURCES + name, tablePrefix),
                    patience.find() ? Duration.parse(patience.group(1)) : null));
        }
        return migrations;
    }

    /**
     * The name a variant of a script carries for a database: {@code h2},
     * {@code postgresql}, {@code mysql}, {@code mariadb}, {@code oracle} or
     * {@code sqlserver}.
     */
    private static String database(String databaseProductName) {
        String name = (databaseProductName != null) ? databaseProductName.toLowerCase(Locale.ROOT) : "";
        if (name.contains("sql server")) {
            return "sqlserver";
        }
        for (String known : List.of("oracle", "postgresql", "mariadb", "mysql", "h2")) {
            if (name.contains(known)) {
                return known;
            }
        }
        return "unknown";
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
        List<String> statements = new ArrayList<>();
        for (String statement : script.replaceAll("(?m)^--.*$", "").split(";")) {
            if (!statement.isBlank()) {
                statements.add(statement.strip().replace(DEFAULT_TABLE_PREFIX, tablePrefix));
            }
        }
        return statements;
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
        // the version table may be there for a receiver in the same database
        if (!migrator.started() && jdbc.tableExists(outboxTable(tablePrefix))) {
            migrator.baseline(migrations.subList(0, 1));
        }
        return migrator.migrate(migrations);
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
