package org.easyssf.receiver.jdbc;

import java.util.List;

import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.junit.jupiter.api.Tag;

/**
 * The stores on Microsoft SQL Server that somebody started, see {@link ExternalDatabase}.
 * Tagged {@code database-external}: no build runs it, the profile
 * {@code external-database-tests} does.
 */
@Tag("database-external")
class SqlServerJdbcSsfStoresTests extends AbstractJdbcSsfStoresTests {

    @Override
    protected SsfJdbcOperations emptyDatabase() {
        return ExternalDatabase.SQLSERVER.empty();
    }

    @Override
    protected List<String> typesThatCompareInexactly() {
        return List.of("NVARCHAR(256) COLLATE Latin1_General_100_CI_AS",
                "NVARCHAR(256) COLLATE Latin1_General_100_CI_AI");
    }

    @Override
    protected boolean hadTablesBeforeTheSchemaHadVersions() {
        return false;
    }

}
