package org.easyssf.core.jdbc;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.easyssf.core.support.SsfAssert;

/**
 * Reads the migrations of a schema from SQL scripts that are named as Flyway names them:
 * {@code V2__what_it_does.sql}, with a variant for a database where its SQL differs,
 * {@code V2__what_it_does.mysql.sql}. A script holds statements that end with a semicolon
 * and comments on lines of their own that start with {@code --}; no statement holds a
 * semicolon.
 *
 * <p>
 * A script that takes long says how long other nodes wait for it, see
 * {@link SsfJdbcMigrator.Migration#patience()}, in a comment line with an ISO-8601
 * duration:
 *
 * <pre>{@code
 * -- patience: PT30M
 * }</pre>
 */
public final class SsfJdbcScripts {

    private static final Pattern PATIENCE = Pattern.compile("(?m)^--\\s*patience:\\s*(\\S+)\\s*$");

    private static final Pattern NAME = Pattern.compile("V(\\d+)__(\\w+)");

    private SsfJdbcScripts() {
    }

    /**
     * @param names the migrations in their order, by the name of their script without the
     * suffix: {@code V1__baseline}
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * which chooses the variant of a script where there is one, see
     * {@link #database(String)}; may be {@code null}
     * @param reader returns the text of a script by its file name
     * ({@code V1__baseline.mysql.sql}) and {@code null} if there is none. A module reads
     * its own resources, as this one is not handed the ones of another
     * @param statement what becomes of each statement, to put a table prefix in for
     * instance
     * @return the migrations: the number and the words of the name, and the statements of
     * the variant for the database or else of the script for all
     * @throws IllegalArgumentException if a name is not one of a migration or a migration
     * has no script
     */
    public static List<SsfJdbcMigrator.Migration> migrations(List<String> names, String databaseProductName,
            Function<String, String> reader, UnaryOperator<String> statement) {
        SsfAssert.notNull(names, "names must not be null");
        SsfAssert.notNull(reader, "reader must not be null");
        SsfAssert.notNull(statement, "statement must not be null");
        String database = database(databaseProductName);
        List<SsfJdbcMigrator.Migration> migrations = new ArrayList<>();
        for (String name : names) {
            Matcher parts = NAME.matcher(name);
            SsfAssert.isTrue(parts.matches(), "not the name of a migration: " + name);
            // the script for this database, or the one for all
            String script = reader.apply(name + "." + database + ".sql");
            if (script == null) {
                script = reader.apply(name + ".sql");
            }
            SsfAssert.notNull(script, "the script is missing: " + name + ".sql");
            Matcher patience = PATIENCE.matcher(script);
            migrations.add(new SsfJdbcMigrator.Migration(Integer.parseInt(parts.group(1)),
                    parts.group(2).replace('_', ' '), statements(script).stream().map(statement).toList(),
                    patience.find() ? Duration.parse(patience.group(1)) : null));
        }
        return migrations;
    }

    /**
     * @param script the text of a script
     * @return its statements in their order, without the comment lines and the semicolons
     */
    public static List<String> statements(String script) {
        SsfAssert.notNull(script, "script must not be null");
        List<String> statements = new ArrayList<>();
        for (String statement : script.replaceAll("(?m)^--.*$", "").split(";")) {
            if (!statement.isBlank()) {
                statements.add(statement.strip());
            }
        }
        return statements;
    }

    /**
     * The name the variant of a script carries for a database.
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * see {@link SsfJdbcOperations#databaseProductName()}; may be {@code null}
     * @return {@code h2}, {@code postgresql}, {@code mysql}, {@code mariadb},
     * {@code oracle} or {@code sqlserver}; {@code unknown} for any other
     */
    public static String database(String databaseProductName) {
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

}
