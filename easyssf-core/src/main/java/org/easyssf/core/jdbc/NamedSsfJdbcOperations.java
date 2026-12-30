package org.easyssf.core.jdbc;

import java.util.List;

/**
 * The operations of another one under the name of a database that is given, see
 * {@link SsfJdbcOperations#withDatabase(SsfJdbcDatabase)}.
 */
final class NamedSsfJdbcOperations implements SsfJdbcOperations {

    private final SsfJdbcOperations operations;

    private final String databaseProductName;

    NamedSsfJdbcOperations(SsfJdbcOperations operations, String databaseProductName) {
        this.operations = operations;
        this.databaseProductName = databaseProductName;
    }

    @Override
    public int update(String sql, Object... args) {
        return this.operations.update(sql, args);
    }

    @Override
    public <T> List<T> query(String sql, SsfJdbcRowMapper<T> mapper, Object... args) {
        return this.operations.query(sql, mapper, args);
    }

    @Override
    public <T> List<T> query(String sql, int maxRows, SsfJdbcRowMapper<T> mapper, Object... args) {
        return this.operations.query(sql, maxRows, mapper, args);
    }

    @Override
    public void execute(String sql) {
        this.operations.execute(sql);
    }

    @Override
    public boolean tableExists(String table) {
        return this.operations.tableExists(table);
    }

    @Override
    public String databaseProductName() {
        return this.databaseProductName;
    }

    @Override
    public SsfJdbcOperations withDatabase(SsfJdbcDatabase database) {
        return this.operations.withDatabase(database);
    }

}
