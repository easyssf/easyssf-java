package org.easyssf.transmitter.jdbc;

import java.util.List;
import java.util.Locale;

import org.easyssf.core.jdbc.SsfJdbcOperations;

/**
 * What differs between databases in the SQL of the stores: two statements, of which only
 * one is needed.
 *
 * <p>
 * <b>The insert that does nothing when the row is there already.</b> Most databases need
 * nothing special for it. They refuse a duplicate and undo that one statement, which the
 * stores take for "there already": MySQL, MariaDB, Oracle Database, SQL Server and H2 do,
 * and {@link #STANDARD} is for them. PostgreSQL gives up the whole transaction of the
 * caller on a refused statement and has {@link #POSTGRESQL}.
 *
 * <p>
 * <b>The claim that passes over locked rows</b> ({@code SKIP LOCKED}), for drainers that
 * work at the same time. A dialect without it makes the outbox claim in two steps, which
 * is as safe and slower when many drainers go for the same entries.
 *
 * <p>
 * An application with another database, or other wishes, implements this and gives it to
 * the stores.
 */
public interface SsfJdbcDialect {

    /**
     * A plain {@code INSERT}. A duplicate makes the database refuse the statement, which
     * the stores take for "there already". Not for a database that gives up the
     * transaction of the caller on a refused statement, as PostgreSQL does. No claim that
     * passes over locked rows.
     */
    SsfJdbcDialect STANDARD = (table, columns, keyColumns) -> insert(table, columns, "");

    /**
     * {@code INSERT ... ON CONFLICT DO NOTHING}: a duplicate is no error, so a
     * transaction of the caller goes on. Claims with
     * {@code UPDATE ... WHERE ID IN (SELECT ... FOR UPDATE SKIP LOCKED)}.
     */
    SsfJdbcDialect POSTGRESQL = new SsfJdbcDialect() {

        @Override
        public String insertIgnoringDuplicates(String table, List<String> columns, List<String> keyColumns) {
            return insert(table, columns, " ON CONFLICT (" + String.join(", ", keyColumns) + ") DO NOTHING");
        }

        @Override
        public String claimSkippingLocked(String table, String candidates, int limit) {
            return "UPDATE " + table + " SET CLAIM_TOKEN = ?, CLAIMED_UNTIL = ? WHERE ID IN (" + candidates + " LIMIT "
                    + limit + " FOR UPDATE OF o SKIP LOCKED)";
        }

    };

    /**
     * MySQL 8 and MariaDB 10.6 or newer. A plain {@code INSERT}, on purpose: their
     * {@code INSERT IGNORE} ignores more than duplicates. It turns a value that does not
     * fit its column into a warning and stores it cut off, and a SET that is cut off must
     * not be stored. Claims as PostgreSQL does, with the rows to take in a derived table,
     * as these databases do not let an update read its own table otherwise.
     */
    SsfJdbcDialect MYSQL = new SsfJdbcDialect() {

        @Override
        public String insertIgnoringDuplicates(String table, List<String> columns, List<String> keyColumns) {
            return insert(table, columns, "");
        }

        @Override
        public String claimSkippingLocked(String table, String candidates, int limit) {
            return "UPDATE " + table + " SET CLAIM_TOKEN = ?, CLAIMED_UNTIL = ? WHERE ID IN (SELECT ID FROM ("
                    + candidates + " LIMIT " + limit + " FOR UPDATE SKIP LOCKED) c)";
        }

    };

    /**
     * Microsoft SQL Server. A plain {@code INSERT}; a refused duplicate does not end the
     * transaction of the caller. Claims with the hints of a queue: the rows to take are
     * locked for the update and rows another claim has locked are passed over
     * ({@code UPDLOCK, READPAST}).
     */
    SsfJdbcDialect SQLSERVER = new SsfJdbcDialect() {

        @Override
        public String insertIgnoringDuplicates(String table, List<String> columns, List<String> keyColumns) {
            return insert(table, columns, "");
        }

        @Override
        public String claimSkippingLocked(String table, String candidates, int limit) {
            String from = "SELECT o.ID FROM " + table + " o";
            if (!candidates.startsWith(from)) {
                return null;
            }
            return "UPDATE " + table + " WITH (READPAST) SET CLAIM_TOKEN = ?, CLAIMED_UNTIL = ? WHERE ID IN ("
                    + "SELECT TOP (" + limit + ") o.ID FROM " + table + " o WITH (UPDLOCK, READPAST, ROWLOCK)"
                    + candidates.substring(from.length()) + ")";
        }

    };

    /**
     * @param table the table
     * @param columns the columns of the row, each of which gets a {@code ?}
     * @param keyColumns the columns of the unique key a duplicate violates
     * @return an insert that affects no row, or is refused as a duplicate, when a row
     * with that key exists
     */
    String insertIgnoringDuplicates(String table, List<String> columns, List<String> keyColumns);

    /**
     * The statement that claims entries of the outbox and passes over the rows another
     * claim is taking.
     * @param table the table of the outbox
     * @param candidates a query for the identifiers of the entries to claim, oldest
     * first: {@code SELECT o.ID FROM <table> o WHERE ... ORDER BY ...}, with {@code ?}
     * placeholders of its own
     * @param limit how many entries to claim at most
     * @return an update that sets {@code CLAIM_TOKEN} and {@code CLAIMED_UNTIL}, in that
     * order and before the placeholders of the query, on the first {@code limit} entries
     * of the query that no other statement has locked; {@code null} if the database
     * cannot do that in one statement, which this default returns
     */
    default String claimSkippingLocked(String table, String candidates, int limit) {
        return null;
    }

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
        if (name.contains("mysql") || name.contains("mariadb")) {
            return MYSQL;
        }
        if (name.contains("sql server")) {
            return SQLSERVER;
        }
        return STANDARD;
    }

    private static String insert(String table, List<String> columns, String suffix) {
        return "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                + String.join(", ", columns.stream().map((column) -> "?").toList()) + ")" + suffix;
    }

}
