package org.easyssf.receiver.jdbc;

import java.sql.SQLException;
import java.util.List;

import org.easyssf.core.jdbc.DataSourceSsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;

/**
 * The stores on MariaDB, in a Testcontainers container shared by the tests of the class.
 * Tagged {@code database}: the normal build excludes it, {@code -Pdatabase-tests} runs it
 * (Docker required).
 */
@Tag("database")
class MariaDbJdbcSsfStoresTests extends AbstractJdbcSsfStoresTests {

    private static final String IMAGE = "mariadb:11.8";

    private static final List<String> TABLES = List.of("EASYSSF_PROCESSED_SET", "EASYSSF_REVOCATION",
            "APP_SSF_PROCESSED_SET", "OTHER_REVOCATION", "EASYSSF_POLL_ACK", "EASYSSF_SCHEMA_VERSION");

    private static MariaDBContainer mariadb;

    @BeforeAll
    static void startDatabase() {
        mariadb = new MariaDBContainer(IMAGE);
        mariadb.start();
    }

    @AfterAll
    static void stopDatabase() {
        mariadb.stop();
    }

    @Override
    protected SsfJdbcOperations emptyDatabase() {
        MariaDbDataSource dataSource = new MariaDbDataSource();
        try {
            dataSource.setUrl(mariadb.getJdbcUrl());
            dataSource.setUser(mariadb.getUsername());
            dataSource.setPassword(mariadb.getPassword());
        }
        catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
        SsfJdbcOperations jdbc = new DataSourceSsfJdbcOperations(dataSource);
        for (String table : TABLES) {
            jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
        return jdbc;
    }

    @Override
    protected List<String> typesThatCompareInexactly() {
        // the default collation of MariaDB before 11.5, named so that the test does not
        // depend on the one of the server; the binary one, which ignores trailing
        // spaces; one that is sensitive to case and accents and does not pad, but takes
        // the two ways to write a letter with an accent for the same
        // and the character sets of an old installation, which do not keep every
        // identifier: latin1 cannot be compared with one outside of it, ascii does not
        // keep the accent of the probe, utf8mb3 no character outside of the Basic
        // Multilingual Plane
        return List.of("VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci",
                "VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin",
                "VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_uca1400_nopad_as_cs",
                "VARCHAR(255) CHARACTER SET latin1 COLLATE latin1_bin",
                "VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin",
                "VARCHAR(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_nopad_bin");
    }

}
