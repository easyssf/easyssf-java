package org.easyssf.transmitter.jdbc;

import org.junit.jupiter.api.Tag;

/**
 * {@link JdbcSsfOutboxStoreTests} on PostgreSQL, in a Testcontainers container. Tagged
 * {@code database}: the normal build excludes it, {@code -Pdatabase-tests} runs it
 * (Docker required).
 */
@Tag("database")
class PostgresJdbcSsfOutboxStoreTests extends JdbcSsfOutboxStoreTests {

    @Override
    protected TestDatabase database() {
        return TestDatabase.POSTGRESQL;
    }

}
