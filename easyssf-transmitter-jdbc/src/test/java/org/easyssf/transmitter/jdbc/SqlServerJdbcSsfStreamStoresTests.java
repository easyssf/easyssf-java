package org.easyssf.transmitter.jdbc;

import org.junit.jupiter.api.Tag;

/**
 * {@link JdbcSsfStreamStoresTests} on Microsoft SQL Server that a developer started.
 * Tagged {@code database-external}: no build runs it, {@code -Pexternal-database-tests}
 * does, and it is skipped unless it is told where the database is, see
 * {@link TestDatabase}.
 */
@Tag("database-external")
class SqlServerJdbcSsfStreamStoresTests extends JdbcSsfStreamStoresTests {

    @Override
    protected TestDatabase database() {
        return TestDatabase.SQLSERVER;
    }

}
