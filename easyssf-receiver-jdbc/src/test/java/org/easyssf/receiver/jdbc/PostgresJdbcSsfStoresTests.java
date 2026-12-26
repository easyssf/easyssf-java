package org.easyssf.receiver.jdbc;

import java.util.List;

import org.easyssf.core.jdbc.DataSourceSsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The stores on PostgreSQL, in a Testcontainers container shared by the tests of the
 * class. Tagged {@code database}: the normal build excludes it, {@code -Pdatabase-tests}
 * runs it (Docker required).
 */
@Tag("database")
class PostgresJdbcSsfStoresTests extends AbstractJdbcSsfStoresTests {

    private static final String IMAGE = "postgres:18.4";

    private static final List<String> TABLES = List.of("EASYSSF_PROCESSED_SET", "EASYSSF_REVOCATION",
            "APP_SSF_PROCESSED_SET", "OTHER_REVOCATION", "EASYSSF_POLL_ACK", "EASYSSF_SCHEMA_VERSION");

    private static PostgreSQLContainer postgres;

    @BeforeAll
    static void startDatabase() {
        postgres = new PostgreSQLContainer(IMAGE);
        postgres.start();
    }

    @AfterAll
    static void stopDatabase() {
        postgres.stop();
    }

    @Override
    protected SsfJdbcOperations emptyDatabase() {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        SsfJdbcOperations jdbc = new DataSourceSsfJdbcOperations(dataSource);
        for (String table : TABLES) {
            jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
        // PostgreSQL compares exactly unless a column is given a collation that does not
        jdbc.execute("CREATE COLLATION IF NOT EXISTS EASYSSF_IGNORES_CASE "
                + "(provider = icu, locale = 'und-u-ks-level1', deterministic = false)");
        // sensitive to case and accents, but takes the two ways to write a letter with
        // an accent for the same
        jdbc.execute("CREATE COLLATION IF NOT EXISTS EASYSSF_UNICODE "
                + "(provider = icu, locale = 'und', deterministic = false)");
        return jdbc;
    }

    @Override
    protected List<String> typesThatCompareInexactly() {
        return List.of("VARCHAR(255) COLLATE EASYSSF_IGNORES_CASE", "VARCHAR(255) COLLATE EASYSSF_UNICODE");
    }

}
