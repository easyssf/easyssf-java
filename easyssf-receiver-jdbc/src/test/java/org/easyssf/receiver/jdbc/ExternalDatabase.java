package org.easyssf.receiver.jdbc;

import java.util.List;
import java.util.Locale;
import javax.sql.DataSource;

import org.easyssf.core.jdbc.DataSourceSsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.junit.jupiter.api.Assumptions;

/**
 * Oracle Database and Microsoft SQL Server, which the tests do not start: running them
 * takes accepting a license, which is for whoever runs them to do. A test is told where
 * the database is with the system properties {@code easyssf.test.oracle.url},
 * {@code .user} and {@code .password}, and {@code easyssf.test.sqlserver.*}; without a
 * URL it is skipped. The driver is found by the URL, so that no class of it is named
 * here.
 */
enum ExternalDatabase {

    ORACLE, SQLSERVER;

    private static final List<String> TABLES = List.of("EASYSSF_PROCESSED_SET", "EASYSSF_REVOCATION",
            "APP_SSF_PROCESSED_SET", "OTHER_REVOCATION", "EASYSSF_POLL_ACK", "EASYSSF_SCHEMA_VERSION",
            "RECEIVER_A_PROCESSED_SET", "RECEIVER_A_REVOCATION", "RECEIVER_A_POLL_ACK", "RECEIVER_A_SCHEMA_VERSION",
            "RECEIVER_B_PROCESSED_SET", "RECEIVER_B_REVOCATION", "RECEIVER_B_POLL_ACK", "RECEIVER_B_SCHEMA_VERSION");

    /** one pool for all tests of a database: a login for every statement is too many */
    private DataSource pool;

    /**
     * @return the database, with none of the tables of the tests
     */
    SsfJdbcOperations empty() {
        String prefix = "easyssf.test." + name().toLowerCase(Locale.ROOT) + ".";
        String url = System.getProperty(prefix + "url");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "no database: " + prefix + "url is not set");
        if (this.pool == null) {
            this.pool = new PooledDataSource(new DriverManagerDataSource(url, System.getProperty(prefix + "user"),
                    System.getProperty(prefix + "password")));
        }
        SsfJdbcOperations jdbc = new DataSourceSsfJdbcOperations(this.pool);
        for (String table : TABLES) {
            jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
        return jdbc;
    }

}
