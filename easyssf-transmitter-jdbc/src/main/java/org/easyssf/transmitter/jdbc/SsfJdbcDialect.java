package org.easyssf.transmitter.jdbc;

import java.util.List;
import java.util.Locale;

/**
 * What differs between databases in the SQL of the stores, which is one statement: an
 * insert that does nothing when the row is there already. Everything else the stores do
 * is SQL every database understands.
 *
 * <p>
 * Most databases need nothing special for it. They refuse a duplicate and undo that one
 * statement, which the stores take for "there already": MySQL, MariaDB, Oracle, SQL
 * Server and H2 do, and {@link #STANDARD} is for them. PostgreSQL gives up the whole
 * transaction of the caller on a refused statement and has {@link #POSTGRESQL}. An
 * application with another database of that kind, or one that wants a duplicate to raise
 * no error at all, implements this and gives it to the stores.
 */
public interface SsfJdbcDialect {

    /**
     * A plain {@code INSERT}. A duplicate makes the database refuse the statement, which
     * the stores take for "there already". Not for a database that gives up the
     * transaction of the caller on a refused statement, as PostgreSQL does.
     *
     * <p>
     * Also the dialect for MySQL and MariaDB, on purpose: their {@code INSERT IGNORE}
     * ignores more than duplicates. It turns a value that does not fit its column into a
     * warning and stores it cut off, and a SET that is cut off must not be stored.
     */
    SsfJdbcDialect STANDARD = (table, columns, keyColumns) -> insert("INSERT INTO ", table, columns, "");

    /**
     * {@code INSERT ... ON CONFLICT DO NOTHING}: a duplicate is no error, so a
     * transaction of the caller goes on.
     */
    SsfJdbcDialect POSTGRESQL = (table, columns, keyColumns) -> insert("INSERT INTO ", table, columns,
            " ON CONFLICT (" + String.join(", ", keyColumns) + ") DO NOTHING");

    /**
     * @param table the table
     * @param columns the columns of the row, each of which gets a {@code ?}
     * @param keyColumns the columns of the unique key a duplicate violates
     * @return an insert that affects no row, or is refused as a duplicate, when a row
     * with that key exists
     */
    String insertIgnoringDuplicates(String table, List<String> columns, List<String> keyColumns);

    /**
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * see {@link SsfJdbcOperations#databaseProductName()}; may be {@code null}
     * @return the dialect for it, {@link #STANDARD} for a database without one
     */
    static SsfJdbcDialect of(String databaseProductName) {
        String name = (databaseProductName != null) ? databaseProductName.toLowerCase(Locale.ROOT) : "";
        if (name.contains("postgres")) {
            return POSTGRESQL;
        }
        return STANDARD;
    }

    private static String insert(String verb, String table, List<String> columns, String suffix) {
        return verb + table + " (" + String.join(", ", columns) + ") VALUES ("
                + String.join(", ", columns.stream().map((column) -> "?").toList()) + ")" + suffix;
    }

}
