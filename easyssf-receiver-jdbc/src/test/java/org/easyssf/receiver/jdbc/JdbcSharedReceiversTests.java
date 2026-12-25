package org.easyssf.receiver.jdbc;

import java.util.UUID;

import org.easyssf.core.jdbc.DataSourceSsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.h2.jdbcx.JdbcDataSource;

/**
 * Several receivers on one H2 database, a new in-memory database for every test.
 */
class JdbcSharedReceiversTests extends AbstractJdbcSharedReceiversTests {

    @Override
    protected SsfJdbcOperations emptyDatabase() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return new DataSourceSsfJdbcOperations(dataSource);
    }

}
