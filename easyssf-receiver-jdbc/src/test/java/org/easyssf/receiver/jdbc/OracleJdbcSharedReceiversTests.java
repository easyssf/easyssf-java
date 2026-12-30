package org.easyssf.receiver.jdbc;

import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.junit.jupiter.api.Tag;

/**
 * {@link AbstractJdbcSharedReceiversTests} on Oracle Database that somebody started, see
 * {@link ExternalDatabase}. Tagged {@code database-external}.
 */
@Tag("database-external")
class OracleJdbcSharedReceiversTests extends AbstractJdbcSharedReceiversTests {

    @Override
    protected SsfJdbcOperations emptyDatabase() {
        return ExternalDatabase.ORACLE.empty();
    }

}
