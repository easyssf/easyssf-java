package org.easyssf.transmitter.jdbc;

import java.util.List;
import java.util.Locale;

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
 * is as safe and slower when many drainers go for the same entries. PostgreSQL and SQL
 * Server have it. MySQL and MariaDB do not, on purpose: to find the oldest entry of each
 * owner the statement reads other entries of that owner, and InnoDB locks the rows an
 * update reads, so that such claims ran into deadlocks with each other and with the
 * statements that record a delivery.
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
     *
     * <p>
     * Also the dialect for MySQL and MariaDB. Their {@code INSERT IGNORE} ignores more
     * than duplicates: it turns a value that does not fit its column into a warning and
     * stores it cut off, and a SET that is cut off must not be stored.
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
     * Microsoft SQL Server, see {@link #sqlServer(boolean)}: with queries that pass over
     * locked rows.
     */
    SsfJdbcDialect SQLSERVER = sqlServer(true);

    /**
     * Microsoft SQL Server. A plain {@code INSERT}; a refused duplicate does not end the
     * transaction of the caller. Claims with the hints of a queue: the rows to take are
     * locked for the update and rows another claim has locked are passed over
     * ({@code UPDLOCK, READPAST}).
     *
     * <p>
     * With its default isolation a query on SQL Server waits for every row another
     * transaction has written and not committed. A SET that an application queued in a
     * transaction of its own is such a row, and the drainer, a poll and the counts would
     * wait until that transaction ends. So the queries that look through the outbox pass
     * over locked rows ({@code READCOMMITTEDLOCK, READPAST}), which also holds for a row
     * another statement of the stores is changing at that instant: an entry that is being
     * claimed or settled is found with the next look. A database with
     * {@code READ_COMMITTED_SNAPSHOT} on does not wait in the first place; the hints are
     * allowed there and do no harm, and are not needed.
     * @param passOverLockedRows whether the queries that look through the outbox pass
     * over locked rows; {@code false} for queries without a hint, which wait, or read a
     * snapshot where the database has that turned on
     */
    static SsfJdbcDialect sqlServer(boolean passOverLockedRows) {
        return new SsfJdbcDialect() {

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

            @Override
            public String passingOverLockedRows() {
                // READCOMMITTEDLOCK: READPAST alone is refused where the database reads
                // a snapshot (READ_COMMITTED_SNAPSHOT)
                return passOverLockedRows ? " WITH (READCOMMITTEDLOCK, READPAST)" : "";
            }

        };
    }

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
     * What follows the name of a table in a query that passes over the rows another
     * transaction has locked instead of waiting for them, with the blank before it. For a
     * database on which a query waits for a row that was written and not committed; most
     * read what was committed and need nothing, which is this default.
     * @return the hint, or an empty text
     */
    default String passingOverLockedRows() {
        return "";
    }

    /**
     * The statements of the stores for this dialect: every statement the stores run, by
     * name. By default the statements of the library, which ask this dialect for the two
     * that differ between databases. A dialect of an installation overrides this to hand
     * out statements of its own, and so is the one place where its SQL is decided:
     *
     * <pre>{@code
     * public SsfTransmitterJdbcStatements statements(String tablePrefix) {
     *     SsfJdbcDialect dialect = this;
     *     return new SsfTransmitterJdbcStatements() {
     *         public SsfJdbcDialect dialect() { return dialect; }
     *         public String tablePrefix() { return tablePrefix; }
     *         public String outboxSelectPending() { return ...; }
     *     };
     * }
     * }</pre>
     * @param tablePrefix the prefix of the table names
     */
    default SsfTransmitterJdbcStatements statements(String tablePrefix) {
        return SsfTransmitterJdbcStatements.of(this, tablePrefix);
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
