package org.easyssf.transmitter.jdbc;

import org.junit.jupiter.api.Tag;

/**
 * {@link JdbcSsfTransmitterTests} on MariaDB, in a Testcontainers container. Tagged
 * {@code database}: the normal build excludes it, {@code -Pdatabase-tests} runs it
 * (Docker required).
 */
@Tag("database")
class MariaDbJdbcSsfTransmitterTests extends JdbcSsfTransmitterTests {

    @Override
    protected TestDatabase database() {
        return TestDatabase.MARIADB;
    }

}
