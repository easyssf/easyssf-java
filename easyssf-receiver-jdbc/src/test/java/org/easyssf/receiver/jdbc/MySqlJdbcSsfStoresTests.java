package org.easyssf.receiver.jdbc;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.easyssf.core.jdbc.DataSourceSsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.mysql.MySQLContainer;

import com.mysql.cj.jdbc.MysqlDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The stores on MySQL, in a Testcontainers container shared by the tests of the class.
 * Tagged {@code database}: the normal build excludes it, {@code -Pdatabase-tests} runs it
 * (Docker required).
 */
@Tag("database")
class MySqlJdbcSsfStoresTests extends AbstractJdbcSsfStoresTests {

    private static final String IMAGE = "mysql:8.4";

    private static final List<String> TABLES = List.of("EASYSSF_PROCESSED_SET", "EASYSSF_REVOCATION",
            "APP_SSF_PROCESSED_SET", "OTHER_REVOCATION", "EASYSSF_POLL_ACK", "EASYSSF_SCHEMA_VERSION");

    private static MySQLContainer mysql;

    @BeforeAll
    static void startDatabase() {
        mysql = new MySQLContainer(IMAGE);
        mysql.start();
    }

    @AfterAll
    static void stopDatabase() {
        mysql.stop();
    }

    @Override
    protected SsfJdbcOperations emptyDatabase() {
        MysqlDataSource dataSource = new MysqlDataSource();
        dataSource.setUrl(mysql.getJdbcUrl());
        dataSource.setUser(mysql.getUsername());
        dataSource.setPassword(mysql.getPassword());
        SsfJdbcOperations jdbc = new DataSourceSsfJdbcOperations(dataSource);
        for (String table : TABLES) {
            jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
        return jdbc;
    }

    @Test
    void unchangedRevocationWithAffectedRowsIsAlreadyRecorded() {
        MysqlDataSource source = new MysqlDataSource();
        String url = mysql.getJdbcUrl();
        source.setUrl(url + (url.contains("?") ? "&" : "?") + "useAffectedRows=true");
        source.setUser(mysql.getUsername());
        source.setPassword(mysql.getPassword());
        JdbcSsfTokenRevocationStore store = new JdbcSsfTokenRevocationStore(new DataSourceSsfJdbcOperations(source),
                JdbcSsfSchema.DEFAULT_TABLE_PREFIX, Duration.ofMinutes(10));
        Instant now = Instant.parse("2026-10-02T10:00:00Z");
        store.setClock(Clock.fixed(now, ZoneOffset.UTC));
        store.revokeSubject("https://idp.example", "alice", now);
        store.revokeSubject("https://idp.example", "alice", now.minusSeconds(60));
        assertThat(store.getSubjectRevokedAt("https://idp.example", "alice")).isEqualTo(now);
    }

    @Override
    protected List<String> typesThatCompareInexactly() {
        // the default collation of MySQL 8, named so that the test does not depend on
        // the one of the server; the binary one of MySQL 5.7, which ignores trailing
        // spaces; one that is sensitive to case and accents, but takes the two ways to
        // write a letter with an accent for the same
        // and the character sets of an old installation, which do not keep every
        // identifier: latin1 cannot be compared with one outside of it, ascii does not
        // keep the accent of the probe, utf8mb3 no character outside of the Basic
        // Multilingual Plane
        return List.of("VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci",
                "VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin",
                "VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs",
                "VARCHAR(255) CHARACTER SET latin1 COLLATE latin1_bin",
                "VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin",
                "VARCHAR(255) CHARACTER SET utf8mb3 COLLATE utf8mb3_bin");
    }

}
