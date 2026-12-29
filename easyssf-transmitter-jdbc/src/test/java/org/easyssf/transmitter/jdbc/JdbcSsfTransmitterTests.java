package org.easyssf.transmitter.jdbc;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.contract.TestClock;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.outbox.SsfOutboxBackoff;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * A transmitter that keeps its streams, their subjects and its outbox in a database, on
 * H2. A second transmitter on the same database stands for a restart, or for another
 * node. The classes that extend this run the same on the other databases.
 */
class JdbcSsfTransmitterTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private final TestClock clock = new TestClock();

    /** the endpoints that were pushed to, and what the receiver answers */
    private final List<URI> pushes = new CopyOnWriteArrayList<>();

    private volatile SsfSetPusher.Result answer = SsfSetPusher.Result.accepted(202);

    private SsfJdbcOperations jdbc;

    private SsfOutboxStore outbox;

    protected TestDatabase database() {
        return TestDatabase.H2;
    }

    @BeforeEach
    void createDatabase() {
        this.jdbc = database().withTables();
        this.outbox = outbox();
    }

    private SsfOutboxStore outbox() {
        return new JdbcSsfOutboxStore(this.jdbc, SsfJdbcDialect.of(this.jdbc.databaseProductName()),
                JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX, this.clock);
    }

    /**
     * A transmitter on the database, as a node of the application builds it. It pushes on
     * the calling thread when a SET is queued.
     */
    private SsfTransmitter transmitter() {
        return SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .streamStore(new JdbcSsfStreamStore(this.jdbc))
            .subjectStore(new JdbcSsfStreamSubjectStore(this.jdbc))
            .outboxStore(outbox())
            .lock(new JdbcSsfTransmitterLock(this.jdbc, SsfJdbcDialect.of(this.jdbc.databaseProductName()),
                    JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX, this.clock))
            .clock(this.clock)
            .pusher((endpoint, authorizationHeader, encodedSet) -> {
                this.pushes.add(endpoint);
                return this.answer;
            })
            .pushExecutor(Runnable::run)
            .build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> sets(Map<String, Object> response) {
        return (Map<String, String>) response.get("sets");
    }

    private Map<SsfOutboxStatus, Long> pushed() {
        return this.outbox.countByStatus(SsfOutboxKinds.PUSH, ISSUER);
    }

    /**
     * What an application asks that does not have the tables created on startup.
     */
    @Test
    void tablesThatAreNotThereAreNamed() {
        assertThat(JdbcSsfTransmitterSchema.missingTables(this.jdbc, JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX))
            .isEmpty();
        assertThat(JdbcSsfTransmitterSchema.missingTables(this.jdbc, "NOWHERE_"))
            .containsExactlyElementsOf(JdbcSsfTransmitterSchema.tables("NOWHERE_"))
            .hasSize(5);
        // tables that are there and at the schema of this release are fine either way
        assertThat(JdbcSsfTransmitterSchema.prepare(this.jdbc, JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX, false))
            .isEmpty();
        assertThat(JdbcSsfTransmitterSchema.prepare(this.jdbc, JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX, true))
            .isEmpty();
        // and ones that are missing stop an application that does not create them
        assertThatIllegalStateException()
            .isThrownBy(() -> JdbcSsfTransmitterSchema.prepare(this.jdbc, "NOWHERE_", false))
            .withMessageContaining("NOWHERE_")
            .withMessageContaining("create it with the script");
    }

    @Test
    void streamAndWhatWaitsForItSurviveARestart() throws Exception {
        SsfStreamConfiguration stream;
        try (SsfTransmitter first = transmitter()) {
            stream = first.streamManagementService()
                .createStream("receiver",
                        SsfStreamRequest.push(ENDPOINT, "Bearer secret", List.of("CaepSessionRevoked"), null));
            this.answer = new SsfSetPusher.Result(SsfSetPusher.Outcome.FAILED, 503, "HTTP 503", null);
            first.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(this.pushes).hasSize(1);
            assertThat(pushed()).containsOnly(Map.entry(SsfOutboxStatus.PENDING, 1L));
        }

        this.answer = SsfSetPusher.Result.accepted(202);
        this.clock.advance(SsfOutboxBackoff.DEFAULT.delayAfter(1));
        try (SsfTransmitter second = transmitter()) {
            // the stream is there, with the receiver it belongs to
            assertThat(second.streamReaderService().getStreams("receiver")).hasSize(1);
            assertThat(second.streamReaderService().getStream("receiver", stream.streamId()).deliveryEndpointUrl())
                .isEqualTo(ENDPOINT);
            // and the SET that could not be pushed goes out with the next one: by this
            // publication, or by the transmitter that looks at its streams as it starts,
            // whichever claims them
            second.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (!pushed().equals(Map.of(SsfOutboxStatus.DELIVERED, 2L)) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(this.pushes).hasSize(3);
            assertThat(pushed()).containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, 2L));
        }
    }

    @Test
    void polledSetsAreFetchedAndAcknowledged() {
        try (SsfTransmitter transmitter = transmitter()) {
            SsfStreamConfiguration stream = transmitter.streamManagementService()
                .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
            String first = transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER).get(0);
            String second = transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER).get(0);

            Map<String, Object> response = transmitter.pollService()
                .poll("receiver", stream.streamId(), Map.of("maxEvents", 1));
            assertThat(sets(response)).containsOnlyKeys(first);
            assertThat(response.get("moreAvailable")).isEqualTo(true);
            // read, not taken: it comes again until it is acknowledged
            response = transmitter.pollService().poll("receiver", stream.streamId(), Map.of("maxEvents", 1));
            assertThat(sets(response)).containsOnlyKeys(first);

            response = transmitter.pollService().poll("receiver", stream.streamId(), Map.of("ack", List.of(first)));
            assertThat(sets(response)).containsOnlyKeys(second);
            assertThat(response.get("moreAvailable")).isEqualTo(false);
            response = transmitter.pollService()
                .poll("receiver", stream.streamId(), Map.of("setErrs", Map.of(second, Map.of("err", "invalid_key"))));
            assertThat(sets(response)).isEmpty();
            assertThat(this.outbox.countByStatus(SsfOutboxKinds.POLL, ISSUER))
                .containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, 1L), Map.entry(SsfOutboxStatus.DEAD_LETTER, 1L));
        }
    }

    @Test
    void pausedStreamKeepsItsSetsAndADisabledOneDropsThem() {
        try (SsfTransmitter transmitter = transmitter()) {
            SsfStreamConfiguration stream = transmitter.streamManagementService()
                .createStream("receiver", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
            transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(this.pushes).isEmpty();
            assertThat(pushed()).containsOnly(Map.entry(SsfOutboxStatus.HELD, 1L));

            transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
            assertThat(this.pushes).hasSize(1);

            this.answer = new SsfSetPusher.Result(SsfSetPusher.Outcome.FAILED, 0, "down", null);
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
            assertThat(pushed()).containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, 1L));
        }
    }

    /**
     * A publisher finds its stream changed while its SET was queued and cannot have the
     * lock of the streams: the SET is published all the same, and its stream is put right
     * in the database once the lock is to be had.
     */
    @Test
    void streamOfAPublisherThatCouldNotLockTheStreamsIsPutRight() throws Exception {
        SsfJdbcDialect dialect = SsfJdbcDialect.of(this.jdbc.databaseProductName());
        AtomicBoolean locked = new AtomicBoolean();
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        SsfTransmitterLock shared = new JdbcSsfTransmitterLock(this.jdbc, dialect,
                JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX, this.clock);
        SsfTransmitterLock lock = new SsfTransmitterLock() {
            @Override
            public boolean tryAcquire(String name, String holder, Duration lease) {
                return !locked.get() && shared.tryAcquire(name, holder, lease);
            }

            @Override
            public void release(String name, String holder) {
                shared.release(name, holder);
            }
        };
        SsfOutboxStore store = new JdbcSsfOutboxStore(this.jdbc, dialect, JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX,
                this.clock) {
            @Override
            public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                Optional<SsfOutboxEntry> queued = super.enqueueIfAbsent(entry);
                if (change != null) {
                    // so that the publisher does not wait for the lock; after the SET is
                    // queued, as the driver of Oracle Database does not write for a
                    // thread that is interrupted
                    Thread.currentThread().interrupt();
                }
                return queued;
            }
        };
        try (SsfTransmitter transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .streamStore(new JdbcSsfStreamStore(this.jdbc))
            .subjectStore(new JdbcSsfStreamSubjectStore(this.jdbc))
            .outboxStore(store)
            .lock(lock)
            .clock(this.clock)
            .build()) {
            SsfStreamConfiguration stream = transmitter.streamManagementService()
                .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
            SsfCaepEvent event = SsfCaepEvent.of("CaepSessionRevoked", null);

            // disabled before the SET is queued
            beforeQueued.set(() -> {
                transmitter.streamManagementService()
                    .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
                locked.set(true);
            });
            try {
                assertThat(transmitter.publish(event, USER)).hasSize(1);
            }
            finally {
                Thread.interrupted();
            }
            assertThat(this.outbox.countByStatus(SsfOutboxKinds.POLL, ISSUER))
                .containsOnly(Map.entry(SsfOutboxStatus.PENDING, 1L));
            locked.set(false);
            awaitOutbox(Map.of());

            // paused when the event is published, enabled before the SET is queued
            transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
            transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
            beforeQueued.set(() -> {
                transmitter.streamManagementService()
                    .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
                locked.set(true);
            });
            try {
                assertThat(transmitter.publish(event, USER)).hasSize(1);
            }
            finally {
                Thread.interrupted();
            }
            assertThat(this.outbox.countByStatus(SsfOutboxKinds.POLL, ISSUER))
                .containsOnly(Map.entry(SsfOutboxStatus.HELD, 1L));
            locked.set(false);
            awaitOutbox(Map.of(SsfOutboxStatus.PENDING, 1L));
            assertThat(sets(transmitter.pollService().poll("receiver", stream.streamId(), Map.of()))).hasSize(1);
        }
    }

    private void awaitOutbox(Map<SsfOutboxStatus, Long> expected) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (!this.outbox.countByStatus(SsfOutboxKinds.POLL, ISSUER).equals(expected)) {
            assertThat(System.nanoTime()).as("waited ten seconds for " + expected).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    @Test
    void streamThatBecomesPushedGetsWhatWaitedToBeFetched() {
        try (SsfTransmitter transmitter = transmitter()) {
            SsfStreamConfiguration stream = transmitter.streamManagementService()
                .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(this.pushes).isEmpty();
            transmitter.streamManagementService()
                .updateStream("receiver", stream.streamId(),
                        SsfStreamRequest.builder()
                            .delivery(org.easyssf.core.stream.SsfStreamDelivery.push(ENDPOINT))
                            .build());
            assertThat(this.pushes).containsExactly(ENDPOINT);
            assertThat(pushed()).containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, 1L));
        }
    }

    /**
     * The rule that a receiver has one stream is checked by the node that creates the
     * stream. Nodes that create one for the same receiver at the same moment are kept
     * apart by the lock they share, in the database.
     */
    @Test
    void nodesThatCreateAStreamForOneReceiverAtTheSameMomentCreateOne() throws Exception {
        int nodes = 6;
        List<SsfTransmitter> transmitters = new java.util.ArrayList<>();
        for (int node = 0; node < nodes; node++) {
            transmitters.add(transmitter());
        }
        java.util.concurrent.atomic.AtomicInteger created = new java.util.concurrent.atomic.AtomicInteger();
        List<String> refused = new CopyOnWriteArrayList<>();
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        try (java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newFixedThreadPool(nodes)) {
            for (SsfTransmitter node : transmitters) {
                executor.execute(() -> {
                    try {
                        start.await();
                        node.streamManagementService()
                            .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
                        created.incrementAndGet();
                    }
                    catch (org.easyssf.transmitter.stream.SsfTransmitterException ex) {
                        refused.add(ex.getReason().name());
                    }
                    catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            start.countDown();
        }
        try {
            assertThat(created).hasValue(1);
            assertThat(refused).hasSize(nodes - 1).containsOnly("CONFLICT");
            assertThat(transmitters.get(0).streamReaderService().getStreams("receiver")).hasSize(1);
        }
        finally {
            transmitters.forEach(SsfTransmitter::close);
        }
    }

    @Test
    void twoNodesPushASetOnce() {
        try (SsfTransmitter one = transmitter(); SsfTransmitter other = transmitter()) {
            one.streamManagementService()
                .createStream("receiver", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
            // the stream one node created is a stream of the other
            other.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            one.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(this.pushes).hasSize(2);
            assertThat(pushed()).containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, 2L));
            // nothing is left for a tick of either
            this.clock.advance(Duration.ofMinutes(10));
            other.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(this.pushes).hasSize(3);
        }
    }

}
