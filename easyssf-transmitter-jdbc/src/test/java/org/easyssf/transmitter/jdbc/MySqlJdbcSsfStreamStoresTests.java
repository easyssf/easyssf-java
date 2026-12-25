package org.easyssf.transmitter.jdbc;

import org.junit.jupiter.api.Tag;

/**
 * {@link JdbcSsfStreamStoresTests} on MySQL, in a Testcontainers container. Tagged
 * {@code database}: the normal build excludes it, {@code -Pdatabase-tests} runs it
 * (Docker required).
 */
@Tag("database")
class MySqlJdbcSsfStreamStoresTests extends JdbcSsfStreamStoresTests {

    @Override
    protected TestDatabase database() {
        return TestDatabase.MYSQL;
    }

}
