package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.jdbc.JdbcSsfOutboxStore;
import org.easyssf.transmitter.jdbc.JdbcSsfStreamStore;
import org.easyssf.transmitter.jdbc.JdbcSsfTransmitterSchema;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.spring.boot.jdbc.JdbcTemplateSsfJdbcOperations;
import org.easyssf.transmitter.spring.boot.transaction.SsfAfterCommitExecutor;
import org.easyssf.transmitter.thread.SsfTransmitterThreads;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * A transmitter that publishes in the transactions of Spring, with the JDBC stores.
 */
class SsfTransmitterTransactionTests {

    private static final String ISSUER = "https://commit.example";
    private static final String EVENT = "CaepSessionRevoked";

    /**
     * An event is published in a transaction for a paused stream, which another
     * transaction enables before the SET is committed: that change does not see the SET,
     * and the stream is looked at again when the SET is there for others, after the
     * commit.
     */
    @Test
    void setQueuedInATransactionFollowsItsStreamWhenTheTransactionHasCommitted() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var jdbc = new JdbcTemplate(ds);
        var operations = new JdbcTemplateSsfJdbcOperations(jdbc);
        JdbcSsfTransmitterSchema.prepare(operations, JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX, true);
        var beforeInsert = new AtomicReference<Runnable>();
        var store = new JdbcSsfOutboxStore(operations) {
            @Override
            public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                var action = beforeInsert.getAndSet(null);
                if (action != null) {
                    action.run();
                }
                return super.enqueueIfAbsent(entry);
            }
        };
        var workerFinished = new CompletableFuture<Void>();
        var threads = new SsfTransmitterThreads() {
            @Override
            public ThreadFactory streamReconciler(String issuer) {
                return task -> Thread.ofVirtual().unstarted(() -> {
                    task.run();
                    workerFinished.complete(null);
                });
            }
        };
        var lock = SsfTransmitterLock.local();
        var name = SsfTransmitterLock.streamsOf(ISSUER);
        try (var tx = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .streamStore(new JdbcSsfStreamStore(operations))
            .outboxStore(store)
            .lock(lock)
            .threads(threads)
            .afterCommit(new SsfAfterCommitExecutor())
            .build()) {
            var service = tx.streamManagementService();
            var id = service.createStream("r", SsfStreamRequest.poll(List.of(EVENT), null)).streamId();
            service.updateStatus("r", id, SsfStreamStatus.PAUSED, null);
            beforeInsert.set(() -> {
                // A separate transaction enables the stream before the held insert.
                CompletableFuture.runAsync(() -> service.updateStatus("r", id, SsfStreamStatus.ENABLED, null))
                    .orTimeout(10, TimeUnit.SECONDS)
                    .join();
                assertThat(lock.tryAcquire(name, "writer", Duration.ofSeconds(30))).isTrue();
            });
            transaction.executeWithoutResult(status -> {
                try {
                    assertThat(tx.publish(EVENT, SsfSubject.opaque("s"), Map.of(), "k")).hasSize(1);
                }
                finally {
                    lock.release(name, "writer");
                }
                // Give any worker started before commit time to finish.
                workerFinished.completeOnTimeout(null, 2, TimeUnit.SECONDS).join();
            });
            await().atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(jdbc.queryForObject("SELECT STATUS FROM EASYSSF_OUTBOX", String.class))
                    .isEqualTo("PENDING"));
            assertThat((Map<?, ?>) tx.pollService().poll("r", id, Map.of()).get("sets")).hasSize(1);
        }
    }
}
