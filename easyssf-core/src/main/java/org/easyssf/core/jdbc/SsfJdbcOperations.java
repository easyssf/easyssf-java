package org.easyssf.core.jdbc;

import java.util.List;

/**
 * Runs the SQL of the stores. Implement it over whatever the application uses to access
 * its database: {@link DataSourceSsfJdbcOperations} over a {@code DataSource}, or a
 * framework's template so that its transactions and exception translation apply.
 */
public interface SsfJdbcOperations {

    /**
     * Runs an insert, update or delete.
     * @param sql the statement with {@code ?} placeholders
     * @param args the values of the placeholders
     * @return the number of rows affected
     * @throws SsfJdbcDuplicateKeyException if the statement violates a unique constraint
     * @throws SsfJdbcException if the statement fails otherwise
     */
    int update(String sql, Object... args);

    /**
     * Runs a query.
     * @param sql the query with {@code ?} placeholders
     * @param mapper maps each row of the result
     * @param args the values of the placeholders
     * @return the mapped rows
     * @throws SsfJdbcException if the query fails
     */
    <T> List<T> query(String sql, SsfJdbcRowMapper<T> mapper, Object... args);

    /**
     * Runs a query and returns at most {@code maxRows} rows. The limit is applied with
     * {@code Statement.setMaxRows}, which every JDBC driver supports, rather than with
     * the SQL for it, which differs between databases ({@code FETCH FIRST},
     * {@code LIMIT}, {@code TOP}). This default runs the query without a limit and cuts
     * the result; implementations should override it.
     * @param sql the query with {@code ?} placeholders
     * @param maxRows the most rows to return, positive
     * @param mapper maps each row of the result
     * @param args the values of the placeholders
     * @return the mapped rows
     * @throws SsfJdbcException if the query fails
     */
    default <T> List<T> query(String sql, int maxRows, SsfJdbcRowMapper<T> mapper, Object... args) {
        List<T> rows = query(sql, mapper, args);
        return (rows.size() > maxRows) ? List.copyOf(rows.subList(0, maxRows)) : rows;
    }

    /**
     * Runs a statement that returns nothing, for example DDL.
     * @throws SsfJdbcException if the statement fails
     */
    void execute(String sql);

    /**
     * @return whether the table exists
     */
    boolean tableExists(String table);

    /**
     * The name of the database as its JDBC driver reports it
     * ({@code DatabaseMetaData.getDatabaseProductName()}), {@code MySQL} or
     * {@code PostgreSQL} for instance. The stores take it to choose the statements and
     * the schema script that differ between databases.
     * @return the name, or {@code null} if it is not known, which this default returns
     */
    default String databaseProductName() {
        return null;
    }

    /**
     * These operations for a database that is to be taken for another one than its JDBC
     * driver names: a database that speaks the SQL of PostgreSQL or of MySQL and reports
     * a name of its own, or a MariaDB server behind the driver of MySQL, which reports
     * {@code MySQL}. The stores choose their statements and their schema by the name, so
     * a database they do not know by its name gets the ones of the database it is
     * compatible with.
     * @param database the database to take this one for; {@code null} for the one its
     * driver names
     * @return operations that run everything as these do and answer
     * {@link #databaseProductName()} with the name of the given database; these
     * operations for {@code null}
     */
    default SsfJdbcOperations withDatabase(SsfJdbcDatabase database) {
        return (database != null) ? new NamedSsfJdbcOperations(this, database.productName()) : this;
    }

}
