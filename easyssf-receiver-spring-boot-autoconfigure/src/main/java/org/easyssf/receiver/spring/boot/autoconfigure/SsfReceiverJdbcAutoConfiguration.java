package org.easyssf.receiver.spring.boot.autoconfigure;

import java.util.List;
import javax.sql.DataSource;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.jdbc.SsfJdbcMigrator;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.receiver.jdbc.JdbcSsfExpiringStore;
import org.easyssf.receiver.jdbc.JdbcSsfJtiDedupStore;
import org.easyssf.receiver.jdbc.JdbcSsfPollAckStore;
import org.easyssf.receiver.jdbc.JdbcSsfSchema;
import org.easyssf.receiver.jdbc.JdbcSsfTokenRevocationStore;
import org.easyssf.receiver.jdbc.SsfReceiverJdbcStatements;
import org.easyssf.receiver.poll.SsfPollAckStore;
import org.easyssf.receiver.revocation.SsfTokenRevocationStore;
import org.easyssf.receiver.set.SsfJtiDedupStore;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties;
import org.easyssf.receiver.spring.boot.jdbc.JdbcSsfStoreCleanupLifecycle;
import org.easyssf.receiver.spring.boot.jdbc.JdbcTemplateSsfJdbcOperations;
import org.easyssf.receiver.thread.SsfReceiverThreads;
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
 * {@link AutoConfiguration Auto-configuration} that keeps the state of the receiver in
 * the database of the application, if it has a single {@link JdbcOperations}
 * (JdbcTemplate): which SETs were processed and which sessions and subjects were revoked.
 * All instances of the application then share that state.
 *
 * <p>
 * It is processed before the auto-configurations that fall back to the stores that keep
 * the state in memory.
 */
@AutoConfiguration(before = { SsfReceiverAutoConfiguration.class, SsfReceiverResourceServerAutoConfiguration.class },
        afterName = { "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration" })
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass({ JdbcOperations.class, EmbeddedDatabaseConnection.class, JdbcSsfJtiDedupStore.class })
@ConditionalOnSingleCandidate(JdbcOperations.class)
@ConditionalOnBooleanProperty(name = { "easyssf.receiver.enabled", "easyssf.receiver.jdbc.enabled" },
        matchIfMissing = true)
@EnableConfigurationProperties(SsfReceiverProperties.class)
public final class SsfReceiverJdbcAutoConfiguration {

    private static final Log logger = LogFactory.getLog(SsfReceiverJdbcAutoConfiguration.class);

    private static final String SCHEMA_HINT = "set easyssf.receiver.jdbc.initialize-schema=always to have it created "
            + "on startup, or set easyssf.receiver.jdbc.enabled=false to keep the state of the receiver in memory";

    @Bean
    @ConditionalOnMissingBean(SsfJtiDedupStore.class)
    @ConditionalOnBooleanProperty(name = "easyssf.receiver.dedup.enabled", matchIfMissing = true)
    JdbcSsfJtiDedupStore jdbcSsfJtiDedupStore(JdbcOperations jdbc, ObjectProvider<DataSource> dataSource,
            SsfReceiverProperties properties, ObjectProvider<SsfReceiverJdbcStatements> statements) {
        String tablePrefix = properties.getJdbc().getTablePrefix();
        String table = JdbcSsfSchema.processedSetTable(tablePrefix);
        SsfJdbcOperations operations = operations(jdbc, properties);
        JdbcSsfSchema.prepareTable(operations, table,
                JdbcSsfSchema.createProcessedSetTable(tablePrefix, operations.databaseProductName()),
                JdbcSsfSchema.processedSetUpgrades(tablePrefix), prepareSchema(operations, properties, dataSource),
                SCHEMA_HINT);
        JdbcSsfJtiDedupStore store = new JdbcSsfJtiDedupStore(operations, statements(statements, tablePrefix));
        store.setRetention(properties.getDedup().getRetention());
        store.setLease(properties.getDedup().getLease());
        logger.info("Processed SETs are remembered in the table " + table);
        return store;
    }

    @Bean
    @ConditionalOnMissingBean(SsfTokenRevocationStore.class)
    @ConditionalOnClass(name = {
            "org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken",
            "org.springframework.security.oauth2.jwt.Jwt" })
    @ConditionalOnBooleanProperty(name = "easyssf.receiver.resource-server.enabled", matchIfMissing = true)
    JdbcSsfTokenRevocationStore jdbcSsfTokenRevocationStore(JdbcOperations jdbc, ObjectProvider<DataSource> dataSource,
            SsfReceiverProperties properties, ObjectProvider<SsfReceiverJdbcStatements> statements) {
        String tablePrefix = properties.getJdbc().getTablePrefix();
        String table = JdbcSsfSchema.revocationTable(tablePrefix);
        SsfJdbcOperations operations = operations(jdbc, properties);
        JdbcSsfSchema.prepareTable(operations, table,
                JdbcSsfSchema.createRevocationTable(tablePrefix, operations.databaseProductName()),
                prepareSchema(operations, properties, dataSource), SCHEMA_HINT);
        logger.info("Revoked sessions and subjects are kept in the table " + table);
        return new JdbcSsfTokenRevocationStore(operations, statements(statements, tablePrefix),
                properties.getResourceServer().getRevocationTtl());
    }

    /**
     * Keeps the acknowledgements a polling receiver owes its transmitter, so that a SET
     * handled right before a restart is acknowledged afterwards instead of delivered
     * again.
     */
    @Bean
    @ConditionalOnMissingBean(SsfPollAckStore.class)
    JdbcSsfPollAckStore jdbcSsfPollAckStore(JdbcOperations jdbc, ObjectProvider<DataSource> dataSource,
            SsfReceiverProperties properties, ObjectProvider<SsfReceiverJdbcStatements> statements) {
        String tablePrefix = properties.getJdbc().getTablePrefix();
        String table = JdbcSsfSchema.pollAckTable(tablePrefix);
        SsfJdbcOperations operations = operations(jdbc, properties);
        JdbcSsfSchema.prepareTable(operations, table,
                JdbcSsfSchema.createPollAckTable(tablePrefix, operations.databaseProductName()),
                prepareSchema(operations, properties, dataSource), SCHEMA_HINT);
        JdbcSsfPollAckStore store = new JdbcSsfPollAckStore(operations, statements(statements, tablePrefix));
        store.setRetention(properties.getJdbc().getAckRetention());
        store.setDeleteBatchSize(properties.getJdbc().getAckDeleteBatchSize());
        logger.info("Pending poll acknowledgements are kept in the table " + table);
        return store;
    }

    /**
     * Purges the expired rows of the stores every
     * {@code easyssf.receiver.jdbc.cleanup-interval}.
     */
    @Bean
    @ConditionalOnMissingBean
    JdbcSsfStoreCleanupLifecycle jdbcSsfStoreCleanup(ObjectProvider<JdbcSsfExpiringStore> stores,
            SsfReceiverProperties properties, ObjectProvider<SsfReceiverThreads> threads) {
        JdbcSsfStoreCleanupLifecycle cleanup = new JdbcSsfStoreCleanupLifecycle(stores.orderedStream().toList(),
                properties.getJdbc().getCleanupInterval());
        threads.ifAvailable((managed) -> cleanup.setThreadFactory(managed.storeCleanup()));
        if (cleanup.isEnabled()) {
            logger.info(
                    "Expired rows of the easyssf tables are purged every " + properties.getJdbc().getCleanupInterval());
        }
        return cleanup;
    }

    /**
     * The database of the application, under the name the configuration gives it where it
     * is to be taken for a database it is compatible with.
     */
    private static SsfJdbcOperations operations(JdbcOperations jdbc, SsfReceiverProperties properties) {
        return new JdbcTemplateSsfJdbcOperations(jdbc).withDatabase(properties.getJdbc().getDatabase());
    }

    /**
     * The statements of the application if it has a bean of them, else the ones of the
     * library for the tables of the configuration.
     */
    private static SsfReceiverJdbcStatements statements(ObjectProvider<SsfReceiverJdbcStatements> statements,
            String tablePrefix) {
        return statements.getIfAvailable(() -> SsfReceiverJdbcStatements.of(tablePrefix));
    }

    /**
     * Brings the tables to the schema of the release where the application lets the
     * receiver change them: all tables of the stores, by the numbered migrations, each
     * applied once. Where it does not, tables the library versioned have to be at the
     * version of the release; an installation with a migration tool has no rows of the
     * receiver in the version table and is taken at its word.
     * @return whether the tables may be created and changed
     */
    private static boolean prepareSchema(SsfJdbcOperations operations, SsfReceiverProperties properties,
            ObjectProvider<DataSource> dataSource) {
        String tablePrefix = properties.getJdbc().getTablePrefix();
        if (createTables(properties, dataSource)) {
            List<SsfJdbcMigrator.Migration> applied = JdbcSsfSchema.migrate(operations, tablePrefix);
            if (!applied.isEmpty()) {
                logger.info("Brought the tables of the easyssf receiver to schema version "
                        + applied.getLast().version() + ": "
                        + applied.stream()
                            .map((migration) -> migration.version() + " " + migration.description())
                            .toList());
            }
            return true;
        }
        String mismatch = JdbcSsfSchema.mismatch(operations, tablePrefix);
        if (mismatch != null) {
            throw new IllegalStateException("The tables of the easyssf receiver are not at the schema of this release: "
                    + mismatch + ". Apply the scripts in " + JdbcSsfSchema.MIGRATION_LOCATION
                    + ", or set easyssf.receiver.jdbc.initialize-schema=always to have them applied on startup");
        }
        return false;
    }

    private static boolean createTables(SsfReceiverProperties properties, ObjectProvider<DataSource> dataSource) {
        return switch (properties.getJdbc().getInitializeSchema()) {
            case ALWAYS -> true;
            case NEVER -> false;
            case EMBEDDED -> {
                DataSource unique = dataSource.getIfUnique();
                yield unique != null && EmbeddedDatabaseConnection.isEmbedded(unique);
            }
        };
    }

}
