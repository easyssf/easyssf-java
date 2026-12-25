package org.easyssf.receiver.jdbc;

import java.util.List;
import java.util.UUID;

import org.easyssf.core.jdbc.DataSourceSsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.h2.jdbcx.JdbcDataSource;

/**
 * The stores on H2, a new in-memory database for every test.
 */
class JdbcSsfStoresTests extends AbstractJdbcSsfStoresTests {

    @Override
    protected SsfJdbcOperations emptyDatabase() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return new DataSourceSsfJdbcOperations(dataSource);
    }

    @Override
    protected List<String> typesThatCompareInexactly() {
        return List.of("VARCHAR_IGNORECASE(255)");
    }

}
