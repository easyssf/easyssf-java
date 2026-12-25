package org.easyssf.transmitter.jdbc;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.support.SsfAssert;

/**
 * The tables of the JDBC stores of the transmitter. Their definition is a script on the
 * class path: {@value #SCHEMA_RESOURCE} for PostgreSQL, MySQL, MariaDB and H2 alike,
 * {@value #ORACLE_SCHEMA_RESOURCE} for Oracle Database and
 * {@value #SQLSERVER_SCHEMA_RESOURCE} for Microsoft SQL Server, whose types have other
 * names. An installation that manages its schema with a migration tool takes the script
 * from there.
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

    private static final Pattern CREATED = Pattern
        .compile("(?is)^CREATE\\s+(TABLE|(?:UNIQUE\\s+)?INDEX)\\s+(\\w+)(?:\\s+ON\\s+(\\w+))?");

    private JdbcSsfTransmitterSchema() {
    }

    public static String outboxTable(String tablePrefix) {
        return validPrefix(tablePrefix) + "OUTBOX";
    }

    public static String outboxLockTable(String tablePrefix) {
        return validPrefix(tablePrefix) + "OUTBOX_LOCK";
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
        String script;
        // through the class: the script is in a package of the module, which a class
        // loader does not hand out
        try (InputStream resource = JdbcSsfTransmitterSchema.class
            .getResourceAsStream(location.substring(location.lastIndexOf('/') + 1))) {
            SsfAssert.notNull(resource, "the schema script is missing: " + location);
            script = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        List<String> statements = new ArrayList<>();
        for (String statement : script.replaceAll("(?m)^--.*$", "").split(";")) {
            if (!statement.isBlank()) {
                statements.add(statement.strip().replace(DEFAULT_TABLE_PREFIX, tablePrefix));
            }
        }
        return statements;
    }

    /**
     * Creates the tables that do not exist yet, each with its indexes. A table that
     * exists is left as it is.
     * @param jdbc runs the statements
     * @param tablePrefix the prefix of the table names
     * @return the names of the tables that were created
     */
    public static List<String> createTables(SsfJdbcOperations jdbc, String tablePrefix) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        List<String> created = new ArrayList<>();
        for (String statement : statements(tablePrefix, jdbc.databaseProductName())) {
            Matcher what = CREATED.matcher(statement);
            SsfAssert.isTrue(what.find(), "the schema script has a statement that creates neither table nor index");
            boolean table = what.group(1).equalsIgnoreCase("TABLE");
            String name = table ? what.group(2) : what.group(3);
            if (table && !jdbc.tableExists(name)) {
                jdbc.execute(statement);
                created.add(name);
            }
            else if (!table && created.contains(name)) {
                // the indexes of a table that was just created
                jdbc.execute(statement);
            }
        }
        return created;
    }

}
