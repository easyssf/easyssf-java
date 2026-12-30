package org.easyssf.receiver.jdbc;

import java.util.List;

import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.junit.jupiter.api.Tag;

/**
 * The stores on Oracle Database that somebody started, see {@link ExternalDatabase}.
 * Tagged {@code database-external}: no build runs it, the profile
 * {@code external-database-tests} does.
 */
@Tag("database-external")
class OracleJdbcSsfStoresTests extends AbstractJdbcSsfStoresTests {

    @Override
    protected SsfJdbcOperations emptyDatabase() {
        return ExternalDatabase.ORACLE.empty();
    }

    @Override
    protected List<String> typesThatCompareInexactly() {
        // a collation of a column takes MAX_STRING_SIZE=EXTENDED, which is not how the
        // database comes (ORA-43929): as it comes, a VARCHAR2 is compared exactly
        return List.of();
    }

    @Override
    protected boolean hadTablesBeforeTheSchemaHadVersions() {
        return false;
    }

}
