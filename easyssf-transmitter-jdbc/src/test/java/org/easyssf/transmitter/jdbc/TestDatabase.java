package org.easyssf.transmitter.jdbc;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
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

    private static final List<String> TABLES = List.of("EASYSSF_OUTBOX", "EASYSSF_LOCK", "EASYSSF_STREAM",
            "EASYSSF_STREAM_SUBJECT", "EASYSSF_RECEIVER", "EASYSSF_SCHEMA_VERSION", "APP_OUTBOX", "APP_LOCK",
            "APP_STREAM", "APP_STREAM_SUBJECT", "APP_RECEIVER", "APP_SCHEMA_VERSION", "FULL_OUTBOX", "FULL_LOCK",
            "FULL_STREAM", "FULL_STREAM_SUBJECT", "FULL_RECEIVER", "MIG_THING", "MIG_SCHEMA_VERSION");

    private JdbcDatabaseContainer<?> container;

    /** one pool for all tests of a database in a container */
    private DataSource pool;

    /** the database of the test that runs */
    private DataSource current;

    /**
     * What the database says of the tables under a prefix: for each table its columns
     * with type, size and whether they may be empty, and its indexes with their columns.
     * Names are in upper case and without the prefix, so that the tables under two
     * prefixes can be compared.
     */
    Map<String, List<String>> describe(String prefix) {
        Map<String, List<String>> tables = new TreeMap<>();
        try (Connection connection = this.current.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();
            for (String suffix : List.of("OUTBOX", "LOCK", "STREAM", "STREAM_SUBJECT", "RECEIVER")) {
                List<String> described = new ArrayList<>();
                // a database keeps names as they were written, or in one case
                for (String table : List.of(prefix + suffix, (prefix + suffix).toLowerCase(Locale.ROOT))) {
                    try (ResultSet columns = metaData.getColumns(connection.getCatalog(), null, table, null)) {
                        while (columns.next()) {
                            described.add(columns.getInt("ORDINAL_POSITION") + " "
                                    + columns.getString("COLUMN_NAME").toUpperCase(Locale.ROOT) + " "
                                    + columns.getString("TYPE_NAME").toUpperCase(Locale.ROOT) + "("
                                    + columns.getInt("COLUMN_SIZE") + ") " + columns.getString("IS_NULLABLE"));
                        }
                    }
                    Map<String, String> indexes = new TreeMap<>();
                    try (ResultSet index = metaData.getIndexInfo(connection.getCatalog(), null, table, false, true)) {
                        while (index.next()) {
                            if (index.getString("INDEX_NAME") != null && index.getString("COLUMN_NAME") != null) {
                                // by what it is on: a name the database made up differs
                                indexes.merge(
                                        index.getString("INDEX_NAME") + " unique=" + !index.getBoolean("NON_UNIQUE"),
                                        index.getString("COLUMN_NAME").toUpperCase(Locale.ROOT),
                                        (columns, column) -> columns + "," + column);
                            }
                        }
                    }
                    indexes.entrySet()
                        .stream()
                        .map((index) -> "index" + index.getKey().substring(index.getKey().lastIndexOf(" unique="))
                                + " on " + index.getValue())
                        .sorted()
                        .forEach(described::add);
                }
                tables.put(suffix, described);
            }
        }
        catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
        return tables;
    }

    /**
     * @return the database of the test that runs, for what {@link SsfJdbcOperations} does
     * not do: reading a result whose columns are not known beforehand
     */
    DataSource current() {
        return this.current;
    }

    /**
     * @return a database without the tables of the transmitter
     */
    SsfJdbcOperations empty() {
        this.current = pooled();
        SsfJdbcOperations jdbc = new DataSourceSsfJdbcOperations(this.current);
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
        JdbcSsfTransmitterSchema.migrate(jdbc, JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX);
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
