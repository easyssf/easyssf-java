package org.easyssf.transmitter.jdbc;

import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;

import org.easyssf.core.jdbc.DataSourceSsfJdbcOperations;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Assumptions;
import org.mariadb.jdbc.MariaDbDataSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.mysql.cj.jdbc.MysqlDataSource;

/**
 * The databases the stores are tested on. H2 is in memory and new for every test; the
 * others run in a Testcontainers container that is started when the first test asks for
 * it and shared by all tests after that, which empty the tables.
 */
enum TestDatabase {

    H2, POSTGRESQL, MYSQL, MARIADB,

    /**
     * Oracle Database that somebody started, see {@link #external()}.
     */
    ORACLE,

    /**
     * Microsoft SQL Server that somebody started, see {@link #external()}.
     */
    SQLSERVER;

    private static final List<String> TABLES = List.of("EASYSSF_OUTBOX", "EASYSSF_OUTBOX_LOCK", "EASYSSF_STREAM",
            "EASYSSF_STREAM_SUBJECT", "EASYSSF_RECEIVER", "APP_OUTBOX", "APP_OUTBOX_LOCK", "APP_STREAM",
            "APP_STREAM_SUBJECT", "APP_RECEIVER");

    private JdbcDatabaseContainer<?> container;

    /** one pool for all tests of a database in a container */
    private DataSource pool;

    /**
     * @return a database without the tables of the transmitter
     */
    SsfJdbcOperations empty() {
        SsfJdbcOperations jdbc = new DataSourceSsfJdbcOperations(pooled());
        if (this != H2) {
            for (String table : TABLES) {
                jdbc.execute("DROP TABLE IF EXISTS " + table);
            }
        }
        return jdbc;
    }

    /**
     * @return a database with the tables of the transmitter, empty
     */
    SsfJdbcOperations withTables() {
        SsfJdbcOperations jdbc = empty();
        JdbcSsfTransmitterSchema.createTables(jdbc, JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX);
        return jdbc;
    }

    private synchronized DataSource pooled() {
        if (this == H2) {
            // a database of its own for every test
            return dataSource();
        }
        if (this.pool == null) {
            this.pool = new PooledDataSource(dataSource());
        }
        return this.pool;
    }

    private DataSource dataSource() {
        try {
            switch (this) {
                case POSTGRESQL -> {
                    PGSimpleDataSource dataSource = new PGSimpleDataSource();
                    dataSource.setUrl(started().getJdbcUrl());
                    dataSource.setUser(started().getUsername());
                    dataSource.setPassword(started().getPassword());
                    return dataSource;
                }
                case MYSQL -> {
                    MysqlDataSource dataSource = new MysqlDataSource();
                    dataSource.setUrl(started().getJdbcUrl());
                    dataSource.setUser(started().getUsername());
                    dataSource.setPassword(started().getPassword());
                    return dataSource;
                }
                case ORACLE, SQLSERVER -> {
                    return external();
                }
                case MARIADB -> {
                    MariaDbDataSource dataSource = new MariaDbDataSource();
                    dataSource.setUrl(started().getJdbcUrl());
                    dataSource.setUser(started().getUsername());
                    dataSource.setPassword(started().getPassword());
                    return dataSource;
                }
                default -> {
                    JdbcDataSource dataSource = new JdbcDataSource();
                    dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
                    return dataSource;
                }
            }
        }
        catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * A database that runs already: Oracle Database and SQL Server are not started from
     * here, as that takes accepting a license, which is for whoever runs them to do. The
     * test is told where the database is with the system properties
     * {@code easyssf.test.oracle.url}, {@code .user} and {@code .password}, and
     * {@code easyssf.test.sqlserver.*}; without a URL it is skipped. The driver is found
     * by the URL, so that no class of it is named here.
     */
    private DataSource external() {
        String prefix = "easyssf.test." + name().toLowerCase(Locale.ROOT) + ".";
        String url = System.getProperty(prefix + "url");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "no database: " + prefix + "url is not set");
        String user = System.getProperty(prefix + "user");
        String password = System.getProperty(prefix + "password");
        return new DriverManagerDataSource(url, user, password);
    }

    private synchronized JdbcDatabaseContainer<?> started() {
        if (this.container == null) {
            this.container = switch (this) {
                case POSTGRESQL -> new PostgreSQLContainer("postgres:18.4");
                case MYSQL -> new MySQLContainer("mysql:8.4");
                case MARIADB -> new MariaDBContainer("mariadb:11.8");
                default -> throw new IllegalStateException("H2 runs in memory");
            };
            // stopped by Testcontainers when the tests are over
            this.container.start();
        }
        return this.container;
    }

}
