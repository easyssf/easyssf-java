package org.easyssf.transmitter.jdbc;

import org.junit.jupiter.api.Tag;

/**
 * {@link JdbcSsfTransmitterTests} on Oracle Database that a developer started. Tagged
 * {@code database-external}: no build runs it, {@code -Pexternal-database-tests} does,
 * and it is skipped unless it is told where the database is, see {@link TestDatabase}.
 */
@Tag("database-external")
class OracleJdbcSsfTransmitterTests extends JdbcSsfTransmitterTests {

    @Override
    protected TestDatabase database() {
        return TestDatabase.ORACLE;
    }

}
