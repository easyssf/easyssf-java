package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.awaitility.Awaitility;
import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.jdbc.SsfJdbcDatabase;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.jdbc.JdbcSsfOutboxStore;
import org.easyssf.transmitter.jdbc.JdbcSsfReceiverRegistrationStore;
import org.easyssf.transmitter.jdbc.JdbcSsfStreamStore;
import org.easyssf.transmitter.jdbc.JdbcSsfStreamSubjectStore;
import org.easyssf.transmitter.jdbc.JdbcSsfTransmitterLock;
import org.easyssf.transmitter.jdbc.SsfJdbcDialect;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.metrics.MicrometerSsfTransmitterMetrics;
import org.easyssf.transmitter.metrics.SsfTransmitterMetrics;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.easyssf.transmitter.spring.boot.actuate.SsfTransmitterOutboxEndpoint;
import org.easyssf.transmitter.spring.boot.health.SsfTransmitterHealthIndicator;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The transmitter in an application with a database, and with a meter registry.
 */
@SuppressWarnings("unchecked")
class SsfTransmitterJdbcAutoConfigurationTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class,
                SsfTransmitterJdbcAutoConfiguration.class, SsfTransmitterMetricsAutoConfiguration.class,
                SsfTransmitterAutoConfiguration.class))
        .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                "easyssf.transmitter.receivers.acme.access-token=secret",
                "spring.datasource.url=jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");

    private static SsfStreamConfiguration polledStream(SsfTransmitter transmitter) {
        return transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
    }

    @Test
    void statePersistsInTheDatabaseOfTheApplication() {
        this.runner.run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SsfStreamStore.class)).isInstanceOf(JdbcSsfStreamStore.class);
            assertThat(context.getBean(SsfStreamSubjectStore.class)).isInstanceOf(JdbcSsfStreamSubjectStore.class);
            assertThat(context.getBean(SsfOutboxStore.class)).isInstanceOf(JdbcSsfOutboxStore.class);
            assertThat(context.getBean(SsfTransmitterLock.class)).isInstanceOf(JdbcSsfTransmitterLock.class);

            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            polledStream(transmitter);
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            // an embedded database gets its tables on startup
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM EASYSSF_STREAM", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT STATUS FROM EASYSSF_OUTBOX", String.class)).isEqualTo("PENDING");
        });
    }

    @Test
    void stateStaysInMemoryWhenTheDatabaseIsNotToBeUsed() {
        this.runner.withPropertyValues("easyssf.transmitter.jdbc.enabled=false").run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SsfStreamStore.class)).isInstanceOf(InMemorySsfStreamStore.class);
            assertThat(context.getBean(SsfOutboxStore.class)).isInstanceOf(InMemorySsfOutboxStore.class);
            assertThat(context).doesNotHaveBean(SsfTransmitterLock.class);
        });
    }

    @Test
    void missingTablesStopTheApplicationWithAHint() {
        this.runner.withPropertyValues("easyssf.transmitter.jdbc.initialize-schema=never").run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("EASYSSF_OUTBOX")
                .hasMessageContaining("easyssf.transmitter.jdbc.initialize-schema=always");
        });
    }

    @Test
    void tablesThatAreNotAtTheSchemaOfTheReleaseStopTheApplicationThatDoesNotMigrate() {
        // one database for the starts of this test
        ApplicationContextRunner database = this.runner
            .withPropertyValues("spring.datasource.url=jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        database.run((context) -> {
            assertThat(context).hasNotFailed();
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            // the tables were brought to the version of the release and say so
            assertThat(jdbc.queryForObject("SELECT MAX(VERSION) FROM EASYSSF_SCHEMA_VERSION", Integer.class))
                .isEqualTo(3);
            // as a migration leaves them that failed half way
            jdbc.update("UPDATE EASYSSF_SCHEMA_VERSION SET FINISHED_AT = NULL");
        });
        database.withPropertyValues("easyssf.transmitter.jdbc.initialize-schema=never").run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("not at the schema of this release")
                .hasMessageContaining("migration 1 of 'transmitter' (baseline) was started and did not finish")
                .hasMessageContaining("org/easyssf/transmitter/jdbc/migration/");
        });
        // nor does one that migrates go on over it
        database.withPropertyValues("easyssf.transmitter.jdbc.initialize-schema=always")
            .run((context) -> assertThat(context).hasFailed());

        // an installation whose migration tool keeps the versions has no such table
        database
            .withPropertyValues("easyssf.transmitter.jdbc.initialize-schema=never",
                    "easyssf.transmitter.jdbc.enabled=false")
            .run((context) -> context.getBean(JdbcTemplate.class).execute("DROP TABLE EASYSSF_SCHEMA_VERSION"));
        database.withPropertyValues("easyssf.transmitter.jdbc.initialize-schema=never")
            .run((context) -> assertThat(context).hasNotFailed());
    }

    /**
     * A database that is compatible with another and reports a name of its own is taken
     * for the one the configuration names: tables and statements are of that database.
     */
    @Test
    void databaseIsTakenForTheOneTheConfigurationNames() {
        this.runner.withPropertyValues("easyssf.transmitter.jdbc.database=h2").run((context) -> {
            assertThat(context).hasNotFailed();
            polledStream(context.getBean(SsfTransmitter.class));
        });
        // named in any case, with or without a hyphen
        this.runner.withPropertyValues("easyssf.transmitter.jdbc.database=SQL-Server")
            .run((context) -> assertThat(context.getBean(SsfTransmitterProperties.class).getJdbc().getDatabase())
                .isEqualTo(SsfJdbcDatabase.SQLSERVER));
    }

    @Test
    void tablesGetThePrefixOfTheApplication() {
        this.runner.withPropertyValues("easyssf.transmitter.jdbc.table-prefix=APP_").run((context) -> {
            assertThat(context).hasNotFailed();
            polledStream(context.getBean(SsfTransmitter.class));
            assertThat(context.getBean(JdbcTemplate.class)
                .queryForObject("SELECT COUNT(*) FROM APP_STREAM", Integer.class)).isEqualTo(1);
        });
    }

    @Test
    void storeAndDialectOfTheApplicationAreUsed() {
        this.runner.withUserConfiguration(OwnDialectAndStreamStore.class).run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SsfStreamStore.class)).isInstanceOf(InMemorySsfStreamStore.class);
            assertThat(context.getBean(SsfOutboxStore.class)).isInstanceOf(JdbcSsfOutboxStore.class);
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            polledStream(transmitter);
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(OwnDialectAndStreamStore.inserts).contains("EASYSSF_OUTBOX");
        });
    }

    @Test
    void outboxIsDrainedAsThePropertiesSay() {
        this.runner
            .withPropertyValues("easyssf.transmitter.outbox.max-attempts=3", "easyssf.transmitter.outbox.backoff=2s,1m",
                    "easyssf.transmitter.outbox.batch-size=25", "easyssf.transmitter.outbox.pending-max-age=2h")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                var settings = context.getBean(org.easyssf.transmitter.spring.boot.SsfTransmitterProperties.class)
                    .getOutbox()
                    .toPushSettings();
                assertThat(settings.batchSize()).isEqualTo(25);
                assertThat(settings.backoff().maxAttempts()).isEqualTo(3);
                assertThat(settings.backoff().delays()).containsExactly(java.time.Duration.ofSeconds(2),
                        java.time.Duration.ofMinutes(1));
                assertThat(settings.pendingMaxAge()).isEqualTo(java.time.Duration.ofHours(2));
            });
    }

    @Test
    void transmitterIsMeasuredWhenThereIsAMeterRegistry() {
        this.runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new).run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SsfTransmitterMetrics.class))
                .isInstanceOf(MicrometerSsfTransmitterMetrics.class);
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            SsfStreamConfiguration stream = polledStream(transmitter);
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            transmitter.pollService().poll("acme", stream.streamId(), Map.of());

            MeterRegistry registry = context.getBean(MeterRegistry.class);
            assertThat(registry.get("easyssf.transmitter.events")
                .tag("transmitter", ISSUER)
                .tag("receiver", "acme")
                .tag("delivery", "poll")
                .tag("event", "CaepSessionRevoked")
                .counter()
                .count()).isEqualTo(1);
            assertThat(registry.get("easyssf.transmitter.poll.served").tag("receiver", "acme").counter().count())
                .isEqualTo(1);
            // read from the table
            assertThat(registry.get("easyssf.transmitter.outbox.entries")
                .tag("delivery", "poll")
                .tag("status", "pending")
                .gauge()
                .value()).isEqualTo(1);
        });
    }

    @Test
    void receiversAreKeptInTheDatabaseWhenAskedFor() {
        this.runner.run((context) -> assertThat(context.getBean(SsfReceiverRegistrationStore.class))
            .isInstanceOf(InMemorySsfReceiverRegistrationStore.class));
        this.runner
            .withPropertyValues("easyssf.transmitter.jdbc.store-receivers=true",
                    "easyssf.transmitter.receivers.acme.events=CaepSessionRevoked")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                SsfReceiverRegistrationStore receivers = context.getBean(SsfReceiverRegistrationStore.class);
                assertThat(receivers).isInstanceOf(JdbcSsfReceiverRegistrationStore.class);
                // the receiver of the configuration is written there
                assertThat(receivers.findByName(ISSUER, "acme").orElseThrow().events().orElseThrow()).hasSize(1);
                assertThat(context.getBean(JdbcTemplate.class)
                    .queryForObject("SELECT COUNT(*) FROM EASYSSF_RECEIVER", Integer.class)).isEqualTo(1);
            });
    }

    @Test
    void polledSetsAreKeptAsThePropertiesSayAndInstancesMayDeliverAtTheSameTime() {
        this.runner
            .withPropertyValues("easyssf.transmitter.outbox.parallel=true",
                    "easyssf.transmitter.outbox.poll.pending-max-age=2d",
                    "easyssf.transmitter.outbox.poll.dead-letter-retention=3d")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                var outbox = context.getBean(org.easyssf.transmitter.spring.boot.SsfTransmitterProperties.class)
                    .getOutbox();
                assertThat(outbox.toPushSettings().parallel()).isTrue();
                assertThat(outbox.toPollSettings().kind()).isEqualTo("ssf-poll");
                assertThat(outbox.toPollSettings().pendingMaxAge()).isEqualTo(java.time.Duration.ofDays(2));
                assertThat(outbox.toPollSettings().deadLetterRetention()).isEqualTo(java.time.Duration.ofDays(3));
                // and a SET still reaches its receiver
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                SsfStreamConfiguration stream = polledStream(transmitter);
                transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
                assertThat((Map<?, ?>) transmitter.pollService().poll("acme", stream.streamId(), Map.of()).get("sets"))
                    .hasSize(1);
            });
    }

    @Test
    void transmitterIsHealthyWhileItsOutboxCanBeRead() {
        this.runner.withConfiguration(AutoConfigurations.of(SsfTransmitterHealthAutoConfiguration.class))
            .run((context) -> {
                assertThat(context).hasNotFailed();
                Health health = context.getBean(SsfTransmitterHealthIndicator.class).health();
                assertThat(health.getStatus()).isEqualTo(Status.UP);
                // what waits in the outbox is a matter of the metrics
                assertThat(health.getDetails()).isEmpty();
            });
    }

    @Test
    void transmitterIsDownWhenItsOutboxCannotBeReadAndTheAnswerIsKeptForAWhile() {
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean broken = new java.util.concurrent.atomic.AtomicBoolean(true);
        SsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public java.util.Optional<org.easyssf.transmitter.outbox.SsfOutboxEntry> find(String id) {
                asked.incrementAndGet();
                if (broken.get()) {
                    throw new IllegalStateException("no database");
                }
                return super.find(id);
            }
        };
        SsfTransmitterHealthIndicator kept = new SsfTransmitterHealthIndicator(outbox, java.time.Duration.ofMinutes(1));
        assertThat(kept.health().getStatus()).isEqualTo(Status.DOWN);
        broken.set(false);
        // asked again and again, the outbox is asked once
        assertThat(kept.health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(kept.health().getStatus()).isEqualTo(Status.DOWN);
        assertThat(asked).hasValue(1);

        SsfTransmitterHealthIndicator fresh = new SsfTransmitterHealthIndicator(outbox, java.time.Duration.ZERO);
        assertThat(fresh.health().getStatus()).isEqualTo(Status.UP);
        assertThat(fresh.health().getStatus()).isEqualTo(Status.UP);
        assertThat(asked).hasValue(3);
    }

    @Test
    void healthIndicatorCanBeSwitchedOff() {
        this.runner.withConfiguration(AutoConfigurations.of(SsfTransmitterHealthAutoConfiguration.class))
            .withPropertyValues("management.health.easyssf-transmitter.enabled=false")
            .run((context) -> assertThat(context).doesNotHaveBean(SsfTransmitterHealthIndicator.class));
    }

    @Test
    void setPublishedInATransactionIsPushedRightAfterTheCommitAndNotAfterARollback() {
        this.runner.withConfiguration(AutoConfigurations.of(DataSourceTransactionManagerAutoConfiguration.class))
            .withUserConfiguration(RecordingPusher.class)
            // no look through the outbox comes to help: only the commit can push
            .withPropertyValues("easyssf.transmitter.outbox.interval=1h")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                List<String> pushed = context.getBean(RecordingPusher.class).pushed;
                JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
                TransactionTemplate transaction = new TransactionTemplate(
                        context.getBean(PlatformTransactionManager.class));
                transmitter.streamManagementService()
                    .createStream("acme", SsfStreamRequest.push(java.net.URI.create("https://receiver.example/push"),
                            null, List.of("CaepSessionRevoked"), null));

                transaction.executeWithoutResult((status) -> {
                    transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
                    status.setRollbackOnly();
                });
                // rolled back: the SET was never queued, and nothing is pushed
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM EASYSSF_OUTBOX", Integer.class)).isZero();

                transaction.executeWithoutResult((status) -> {
                    transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
                    // queued with the transaction, and not pushed while it is open
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM EASYSSF_OUTBOX", Integer.class)).isEqualTo(1);
                    assertThat(pushed).isEmpty();
                });
                Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).until(() -> pushed.size() == 1);
                Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(5))
                    .until(() -> "DELIVERED"
                        .equals(jdbc.queryForObject("SELECT STATUS FROM EASYSSF_OUTBOX", String.class)));
                assertThat(pushed).hasSize(1);
            });
    }

    @Test
    void outboxIsAnActuatorEndpointWhenTheApplicationExposesIt() {
        ApplicationContextRunner actuator = this.runner
            .withConfiguration(AutoConfigurations.of(SsfTransmitterActuatorAutoConfiguration.class));
        actuator.withPropertyValues("management.endpoint.easyssfoutbox.enabled=false")
            .run((context) -> assertThat(context).doesNotHaveBean(SsfTransmitterOutboxEndpoint.class));
        actuator.run((context) -> {
            assertThat(context).hasNotFailed();
            SsfTransmitterOutboxEndpoint endpoint = context.getBean(SsfTransmitterOutboxEndpoint.class);
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            SsfStreamConfiguration stream = polledStream(transmitter);
            String jti = transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER).get(0);
            // the receiver refuses the SET: it is given up, with its reason
            transmitter.pollService()
                .poll("acme", stream.streamId(), Map.of("setErrs", Map.of(jti, Map.of("err", "invalid_key"))));

            Map<String, Object> poll = (Map<String, Object>) endpoint.outbox().get("poll");
            assertThat((Map<String, Long>) poll.get("counts")).containsEntry("dead_letter", 1L)
                .containsEntry("pending", 0L);
            List<Map<String, Object>> deadLetters = (List<Map<String, Object>>) poll.get("deadLetters");
            assertThat(deadLetters).singleElement().satisfies((entry) -> {
                assertThat(entry).containsEntry("jti", jti)
                    .containsEntry("receiver", "acme")
                    .containsEntry("stream", stream.streamId())
                    .containsEntry("delivery", "poll")
                    .containsEntry("transmitter", ISSUER);
                assertThat(String.valueOf(entry.get("lastError"))).contains("invalid_key");
                // never the SET itself
                assertThat(entry).doesNotContainKey("payload");
            });

            String id = (String) deadLetters.get(0).get("id");
            assertThat(endpoint.retry(id)).containsEntry("status", "pending").containsEntry("attempts", 0);
            assertThat((Map<?, ?>) transmitter.pollService().poll("acme", stream.streamId(), Map.of()).get("sets"))
                .hasSize(1);
            assertThat(endpoint.delete(id)).containsEntry("jti", jti);
            assertThat(endpoint.entry(id)).isNull();
            assertThat(endpoint.retry("unknown")).isNull();
            assertThat(endpoint.delete("unknown")).isNull();
        });
    }

    @Test
    void firstPrivateKeyOfTheJwkSetSignsAndAllArePublished(@TempDir Path directory) throws Exception {
        RSAKey before = NimbusSsfSetSigner.generateKey();
        RSAKey current = NimbusSsfSetSigner.generateKey();
        Path keys = directory.resolve("keys.json");
        // the key before with its public part only, the current one with its private part
        Files.writeString(keys, new JWKSet(List.of(current, before.toPublicJWK())).toString(false));
        this.runner.withPropertyValues("easyssf.transmitter.signing.jwk-set-location=" + keys.toUri())
            .run((context) -> {
                assertThat(context).hasNotFailed();
                NimbusSsfSetSigner signer = context.getBean(NimbusSsfSetSigner.class);
                assertThat(signer.keyId()).isEqualTo(current.getKeyID());
                assertThat(signer.publishedKeyIds()).containsExactly(current.getKeyID(), before.getKeyID());
                assertThat(JWKSet.parse(context.getBean(SsfTransmitter.class).jwkSet()).getKeys()).hasSize(2)
                    .noneMatch(com.nimbusds.jose.jwk.JWK::isPrivate);
            });
        Path key = directory.resolve("key.json");
        Files.writeString(key, current.toJSONString());
        this.runner
            .withPropertyValues("easyssf.transmitter.signing.jwk-set-location=" + keys.toUri(),
                    "easyssf.transmitter.signing.jwk-location=" + key.toUri())
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("jwk-set-location");
            });
    }

    @Test
    void transmitterIsNotMeasuredWhenMetricsAreOff() {
        this.runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withPropertyValues("easyssf.transmitter.metrics.enabled=false")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(SsfTransmitterMetrics.class);
            });
    }

    @Configuration(proxyBeanMethods = false)
    static class RecordingPusher implements SsfSetPusher {

        final List<String> pushed = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public Result push(java.net.URI endpoint, String authorizationHeader, String encodedSet) {
            this.pushed.add(encodedSet);
            return Result.accepted(202);
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class OwnDialectAndStreamStore {

        static final List<String> inserts = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Bean
        SsfStreamStore streamStore() {
            return new InMemorySsfStreamStore();
        }

        @Bean
        SsfJdbcDialect dialect() {
            return (table, columns, keyColumns) -> {
                inserts.add(table);
                return SsfJdbcDialect.STANDARD.insertIgnoringDuplicates(table, columns, keyColumns);
            };
        }

    }

}
