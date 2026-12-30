package org.easyssf.receiver.jdbc;

import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.junit.jupiter.api.Tag;

/**
 * {@link AbstractJdbcSharedReceiversTests} on Microsoft SQL Server that somebody started,
 * see {@link ExternalDatabase}. Tagged {@code database-external}.
 */
@Tag("database-external")
class SqlServerJdbcSharedReceiversTests extends AbstractJdbcSharedReceiversTests {

    @Override
    protected SsfJdbcOperations emptyDatabase() {
        return ExternalDatabase.SQLSERVER.empty();
    }

}
