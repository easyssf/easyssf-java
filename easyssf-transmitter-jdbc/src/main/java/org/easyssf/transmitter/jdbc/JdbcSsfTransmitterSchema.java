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

import org.easyssf.core.support.SsfAssert;

/**
 * The tables of the JDBC stores of the transmitter. Their definition is the script
 * {@value #SCHEMA_RESOURCE} on the class path, one for PostgreSQL, MySQL, MariaDB and H2
 * alike; an installation that manages its schema with a migration tool takes it from
 * there.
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

    private static final Pattern CREATED = Pattern
        .compile("(?is)^CREATE\\s+(TABLE|INDEX)\\s+(\\w+)(?:\\s+ON\\s+(\\w+))?");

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
        validPrefix(tablePrefix);
        String script;
        // through the class: the script is in a package of the module, which a class
        // loader does not hand out
        try (InputStream resource = JdbcSsfTransmitterSchema.class.getResourceAsStream("schema.sql")) {
            SsfAssert.notNull(resource, "the schema script is missing: " + SCHEMA_RESOURCE);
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
        for (String statement : statements(tablePrefix)) {
            Matcher what = CREATED.matcher(statement);
            SsfAssert.isTrue(what.find(), "the schema script has a statement that creates neither table nor index");
            boolean table = what.group(1).toUpperCase(Locale.ROOT).equals("TABLE");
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
