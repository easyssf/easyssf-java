package org.easyssf.core.jdbc;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A database that is taken for another one than its driver names.
 */
class SsfJdbcOperationsTests {

    @Test
    void operationsUnderAnotherNameRunEverythingAsTheOnesTheyAreOf() {
        List<String> run = new ArrayList<>();
        SsfJdbcOperations database = new SsfJdbcOperations() {

            @Override
            public int update(String sql, Object... args) {
                run.add("update " + sql + " " + List.of(args));
                return 3;
            }

            @Override
            public <T> List<T> query(String sql, SsfJdbcRowMapper<T> mapper, Object... args) {
                run.add("query " + sql + " " + List.of(args));
                return List.of();
            }

            @Override
            public <T> List<T> query(String sql, int maxRows, SsfJdbcRowMapper<T> mapper, Object... args) {
                run.add("query " + sql + " at most " + maxRows);
                return List.of();
            }

            @Override
            public void execute(String sql) {
                run.add("execute " + sql);
            }

            @Override
            public boolean tableExists(String table) {
                return table.equals("THERE");
            }

            @Override
            public String databaseProductName() {
                return "EnterpriseDB";
            }

        };
        SsfJdbcOperations named = database.withDatabase(SsfJdbcDatabase.POSTGRESQL);
        assertThat(named.databaseProductName()).isEqualTo("PostgreSQL");
        assertThat(named.update("U", 1, "a")).isEqualTo(3);
        named.query("Q", (row) -> row.getString(1), 2);
        // with the limit of the database, not cut after all rows were read
        named.query("L", 5, (row) -> row.getString(1));
        named.execute("E");
        assertThat(named.tableExists("THERE")).isTrue();
        assertThat(named.tableExists("ELSEWHERE")).isFalse();
        assertThat(run).containsExactly("update U [1, a]", "query Q [2]", "query L at most 5", "execute E");
        // named once more, it is the database under the new name, and under none its own
        assertThat(named.withDatabase(SsfJdbcDatabase.MYSQL).databaseProductName()).isEqualTo("MySQL");
        assertThat(named.withDatabase(null)).isSameAs(database);
        assertThat(database.withDatabase(null)).isSameAs(database);
        // by the names the drivers report, in any case
        assertThat(SsfJdbcDatabase.of("microsoft sql server")).isEqualTo(SsfJdbcDatabase.SQLSERVER);
        assertThat(SsfJdbcDatabase.SQLSERVER.productName()).isEqualTo("Microsoft SQL Server");
        assertThat(SsfJdbcDatabase.of("PostgreSQL")).isEqualTo(SsfJdbcDatabase.POSTGRESQL);
        assertThat(SsfJdbcDatabase.of("EnterpriseDB")).isNull();
        assertThat(SsfJdbcDatabase.of(null)).isNull();
    }

}
