package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.util.List;
import javax.sql.DataSource;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.jdbc.SsfJdbcMigrator;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.transmitter.jdbc.JdbcSsfOutboxStore;
import org.easyssf.transmitter.jdbc.JdbcSsfReceiverRegistrationStore;
import org.easyssf.transmitter.jdbc.JdbcSsfStreamStore;
import org.easyssf.transmitter.jdbc.JdbcSsfStreamSubjectStore;
import org.easyssf.transmitter.jdbc.JdbcSsfTransmitterLock;
import org.easyssf.transmitter.jdbc.JdbcSsfTransmitterSchema;
import org.easyssf.transmitter.jdbc.SsfJdbcDialect;
import org.easyssf.transmitter.jdbc.SsfTransmitterJdbcStatements;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.easyssf.transmitter.spring.boot.jdbc.JdbcTemplateSsfJdbcOperations;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.EmbeddedDatabaseConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * {@link AutoConfiguration Auto-configuration} that keeps the state of the transmitter in
 * the database of the application, if it has a single {@link JdbcOperations}
 * (JdbcTemplate): the streams, their subjects and the outbox the SETs are delivered from.
 * All instances of the application then share the streams and deliver from one outbox,
 * and an event published in a transaction is queued with it.
 *
 * <p>
 * It is processed before the auto-configuration that falls back to the stores that keep
 * everything in memory.
 */
@AutoConfiguration(before = SsfTransmitterAutoConfiguration.class,
        afterName = { "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration" })
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass({ JdbcOperations.class, EmbeddedDatabaseConnection.class, JdbcSsfOutboxStore.class })
@ConditionalOnSingleCandidate(JdbcOperations.class)
@ConditionalOnBooleanProperty(name = { "easyssf.transmitter.enabled", "easyssf.transmitter.jdbc.enabled" },
        matchIfMissing = true)
@EnableConfigurationProperties(SsfTransmitterProperties.class)
public final class SsfTransmitterJdbcAutoConfiguration {

    private static final Log logger = LogFactory.getLog(SsfTransmitterJdbcAutoConfiguration.class);

    /**
     * The database of the transmitter, with its tables in place: created if the
     * properties say so, otherwise required.
     */
    @Bean
    SsfTransmitterDatabase ssfTransmitterDatabase(JdbcOperations jdbc, ObjectProvider<DataSource> dataSource,
            ObjectProvider<SsfJdbcDialect> dialect, ObjectProvider<SsfTransmitterJdbcStatements> statements,
            SsfTransmitterProperties properties) {
        SsfJdbcOperations operations = new JdbcTemplateSsfJdbcOperations(jdbc);
        String tablePrefix = properties.getJdbc().getTablePrefix();
        if (createTables(properties, dataSource)) {
            List<SsfJdbcMigrator.Migration> applied = JdbcSsfTransmitterSchema.migrate(operations, tablePrefix);
            if (!applied.isEmpty()) {
                logger.info("Brought the tables of the SSF transmitter to schema version " + applied.getLast().version()
                        + ": "
                        + applied.stream()
                            .map((migration) -> migration.version() + " " + migration.description())
                            .toList());
            }
        }
        else {
            for (String table : List.of(JdbcSsfTransmitterSchema.outboxTable(tablePrefix),
                    JdbcSsfTransmitterSchema.lockTable(tablePrefix), JdbcSsfTransmitterSchema.streamTable(tablePrefix),
                    JdbcSsfTransmitterSchema.streamSubjectTable(tablePrefix),
                    JdbcSsfTransmitterSchema.receiverTable(tablePrefix))) {
                if (!operations.tableExists(table)) {
                    throw new IllegalStateException(
                            "The table " + table + " of the SSF transmitter is missing: " + "create it with the script "
                                    + JdbcSsfTransmitterSchema.schemaResource(operations.databaseProductName())
                                    + ", set easyssf.transmitter.jdbc.initialize-schema=always to have it created on "
                                    + "startup, or set easyssf.transmitter.jdbc.enabled=false to keep the state of the "
                                    + "transmitter in memory");
                }
            }
            // tables the library brought to a version are checked against this release;
            // an installation with a migration tool has no such table and is trusted
            String mismatch = JdbcSsfTransmitterSchema.mismatch(operations, tablePrefix);
            if (mismatch != null) {
                throw new IllegalStateException("The tables of the SSF transmitter are not at the schema of this "
                        + "release: " + mismatch + ". Apply the scripts under "
                        + JdbcSsfTransmitterSchema.MIGRATION_RESOURCES
                        + ", or set easyssf.transmitter.jdbc.initialize-schema=always to have them applied on startup");
            }
        }
        logger.info("Streams and undelivered SETs of the SSF transmitter are kept in the tables " + tablePrefix + "*");
        SsfJdbcDialect sql = dialect.getIfAvailable(() -> SsfJdbcDialect.of(operations.databaseProductName()));
        // the statements of the application, or the ones its dialect hands out
        return new SsfTransmitterDatabase(operations, sql, tablePrefix,
                statements.getIfAvailable(() -> sql.statements(tablePrefix)));
    }

    @Bean
    @ConditionalOnMissingBean(SsfStreamStore.class)
    JdbcSsfStreamStore jdbcSsfStreamStore(SsfTransmitterDatabase database) {
        return new JdbcSsfStreamStore(database.operations(), database.statements());
    }

    @Bean
    @ConditionalOnMissingBean(SsfStreamSubjectStore.class)
    JdbcSsfStreamSubjectStore jdbcSsfStreamSubjectStore(SsfTransmitterDatabase database) {
        return new JdbcSsfStreamSubjectStore(database.operations(), database.statements());
    }

    @Bean
    @ConditionalOnMissingBean(SsfOutboxStore.class)
    JdbcSsfOutboxStore jdbcSsfOutboxStore(SsfTransmitterDatabase database) {
        return new JdbcSsfOutboxStore(database.operations(), database.statements(), java.time.InstantSource.system());
    }

    /**
     * The receivers in the database, with the ones of the configuration written there.
     */
    @Bean
    @ConditionalOnMissingBean(SsfReceiverRegistrationStore.class)
    @ConditionalOnBooleanProperty(name = "easyssf.transmitter.jdbc.store-receivers")
    JdbcSsfReceiverRegistrationStore jdbcSsfReceiverRegistrationStore(SsfTransmitterDatabase database,
            SsfTransmitterProperties properties, ObjectProvider<SsfTransmitterSettings> settings) {
        JdbcSsfReceiverRegistrationStore store = new JdbcSsfReceiverRegistrationStore(database.operations(),
                database.statements());
        SsfTransmitterAutoConfiguration.registerConfigured(store, properties, settings);
        return store;
    }

    /**
     * The lock the instances of the application share, so that one of them at a time
     * claims what is due.
     */
    @Bean
    @ConditionalOnMissingBean(SsfTransmitterLock.class)
    JdbcSsfTransmitterLock jdbcSsfTransmitterLock(SsfTransmitterDatabase database) {
        return new JdbcSsfTransmitterLock(database.operations(), database.statements(),
                java.time.InstantSource.system());
    }

    private static boolean createTables(SsfTransmitterProperties properties, ObjectProvider<DataSource> dataSource) {
        return switch (properties.getJdbc().getInitializeSchema()) {
            case ALWAYS -> true;
            case NEVER -> false;
            case EMBEDDED -> {
                DataSource unique = dataSource.getIfUnique();
                yield unique != null && EmbeddedDatabaseConnection.isEmbedded(unique);
            }
        };
    }

    /**
     * What the JDBC stores of the transmitter are built on.
     *
     * @param operations runs the SQL, on the JdbcTemplate of the application
     * @param dialect the SQL of the database: the {@link SsfJdbcDialect} bean of the
     * application, or the one for the database
     * @param tablePrefix the prefix of the table names
     * @param statements the SQL of the stores: a bean of the application, or what the
     * dialect hands out
     */
    record SsfTransmitterDatabase(
            SsfJdbcOperations operations,
            SsfJdbcDialect dialect,
            String tablePrefix,
            SsfTransmitterJdbcStatements statements
    ) {
    }

}
