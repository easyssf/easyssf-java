package org.easyssf.transmitter;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.transmitter.contract.TestClock;
import org.easyssf.transmitter.delivery.SsfEventDispatcher;
import org.easyssf.transmitter.delivery.push.SsfPushDeliveryHandler;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Outcome;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Result;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxBackoff;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxOutcome;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Push delivery (RFC 8935) against a receiver that accepts, refuses and fails. The pushes
 * run on the calling thread when a SET is queued, and time passes when a test says so.
 */
class SsfPushDeliveryTests {

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    private final TestClock clock = new TestClock();

    private final InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore(this.clock);

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder("https://transmitter.example").build(), signer)
        .outboxStore(this.outbox)
        .clock(this.clock)
        .pusher(this.pusher)
        .pushExecutor(Runnable::run)
        .build();

    private Map<SsfOutboxStatus, Long> outboxCounts() {
        return this.outbox.countByStatus(SsfOutboxKinds.PUSH, this.transmitter.getIssuer());
    }

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    private SsfStreamConfiguration createPushStream(String authorizationHeader) {
        return this.transmitter.streamManagementService()
            .createStream("receiver",
                    SsfStreamRequest.push(ENDPOINT, authorizationHeader, List.of("CaepSessionRevoked"), null));
    }

    private String publish() {
        return this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER).get(0);
    }

    private static String jti(RecordingSetPusher.Push push) throws Exception {
        return SignedJWT.parse(push.encodedSet()).getJWTClaimsSet().getJWTID();
    }

    @Test
    void nothingIsPushedToAPausedStream() {
        SsfStreamConfiguration stream = createPushStream(null);
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        publish();
        this.transmitter.streamManagementService().requestVerification("receiver", stream.streamId(), "abc");
        assertThat(this.pusher.pushes).isEmpty();

        // what was held is pushed once the stream is enabled again
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(this.pusher.pushes).hasSize(2);
    }

    @Test
    void nothingIsPushedToADisabledStream() {
        SsfStreamConfiguration stream = createPushStream(null);
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.transmitter.streamManagementService().requestVerification("receiver", stream.streamId(), "abc");
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(this.pusher.pushes).isEmpty();
    }

    @Test
    void nothingIsPushedAfterTheStreamWasDeleted() {
        SsfStreamConfiguration stream = createPushStream(null);
        this.pusher.result = new Result(Outcome.FAILED, 0, "down", null);
        publish();
        this.transmitter.streamManagementService().deleteStream("receiver", stream.streamId());
        this.pusher.result = Result.accepted(202);
        createPushStream(null);
        publish();
        assertThat(this.pusher.pushes).hasSize(2);
    }

    @Test
    void noAuthorizationIsSentWhenTheReceiverAskedForNone() {
        createPushStream(null);
        publish();
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(this.pusher.pushes.get(0).endpoint()).isEqualTo(ENDPOINT);
        assertThat(this.pusher.pushes.get(0).authorizationHeader()).isNull();
    }

    @Test
    void authorizationOfTheStreamIsSent() throws Exception {
        createPushStream("Bearer secret");
        String jti = publish();
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(this.pusher.pushes.get(0).authorizationHeader()).isEqualTo("Bearer secret");
        assertThat(jti(this.pusher.pushes.get(0))).isEqualTo(jti);
    }

    @Test
    void refusedSetIsNotSentAgain() throws Exception {
        createPushStream(null);
        this.pusher.result = new Result(Outcome.REFUSED, 400, "invalid_request", "test");
        String refused = publish();
        this.pusher.result = Result.accepted(202);
        this.clock.advance(Duration.ofDays(1));
        String accepted = publish();
        assertThat(this.pusher.pushes).hasSize(2);
        assertThat(jti(this.pusher.pushes.get(0))).isEqualTo(refused);
        assertThat(jti(this.pusher.pushes.get(1))).isEqualTo(accepted);
        assertThat(outboxCounts()).containsOnly(Map.entry(SsfOutboxStatus.DEAD_LETTER, 1L),
                Map.entry(SsfOutboxStatus.DELIVERED, 1L));
    }

    @Test
    void setThatCouldNotBePushedIsTriedAgainWhenItsBackoffHasPassed() throws Exception {
        createPushStream(null);
        this.pusher.result = new Result(Outcome.FAILED, 503, "HTTP 503", null);
        String failed = publish();
        assertThat(this.pusher.pushes).hasSize(1);

        // not before its time: the next SET does not bring it along
        this.pusher.result = Result.accepted(202);
        String next = publish();
        assertThat(this.pusher.pushes).hasSize(2);
        assertThat(jti(this.pusher.pushes.get(1))).isEqualTo(next);

        this.clock.advance(SsfOutboxBackoff.DEFAULT.delayAfter(1));
        String last = publish();
        assertThat(this.pusher.pushes).hasSize(4);
        assertThat(jti(this.pusher.pushes.get(2))).isEqualTo(failed);
        assertThat(jti(this.pusher.pushes.get(3))).isEqualTo(last);
        assertThat(outboxCounts()).containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, 3L));
    }

    @Test
    void setThatIsQueuedAnewByItsOperatorIsPushedAtOnce() throws Exception {
        createPushStream(null);
        this.pusher.result = new Result(Outcome.REFUSED, 400, "invalid_request", null);
        String refused = publish();
        assertThat(outboxCounts()).containsOnly(Map.entry(SsfOutboxStatus.DEAD_LETTER, 1L));
        String id = this.transmitter.outboxAdministration().deadLetters(SsfOutboxKinds.PUSH, 10).get(0).id();

        // nothing is queued anew: nothing is pushed
        this.pusher.result = Result.accepted(202);
        assertThat(this.transmitter.outboxAdministration().retry(SsfOutboxKinds.PUSH, List.of("unknown"))).isZero();
        assertThat(this.pusher.pushes).hasSize(1);

        // no SET, no change of a stream and no tick in between
        assertThat(this.transmitter.outboxAdministration().retry(SsfOutboxKinds.PUSH, List.of(id))).isEqualTo(1);
        assertThat(this.pusher.pushes).hasSize(2);
        assertThat(jti(this.pusher.pushes.get(1))).isEqualTo(refused);
        assertThat(outboxCounts()).containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, 1L));
    }

    @Test
    void nothingIsPushedToAnEndpointThePolicyRefusesByThen() {
        // allowed when the stream was created; the host leads somewhere else later
        AtomicReference<Optional<String>> refusal = new AtomicReference<>(Optional.empty());
        List<String> asked = new ArrayList<>();
        InMemorySsfOutboxStore store = new InMemorySsfOutboxStore(this.clock);
        try (SsfTransmitter guarded = SsfTransmitter
            .builder(SsfTransmitterSettings.builder("https://transmitter.example").build(), signer)
            .outboxStore(store)
            .clock(this.clock)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .pushEndpointPolicy((endpointUrl, context) -> {
                asked.add(context.receiver() + " " + endpointUrl);
                return refusal.get();
            })
            .build()) {
            guarded.streamManagementService()
                .createStream("receiver", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
            guarded.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(this.pusher.pushes).hasSize(1);
            // for the stream, and again for the push
            assertThat(asked).containsExactly("receiver " + ENDPOINT, "receiver " + ENDPOINT);

            refusal.set(Optional.of("not any more"));
            guarded.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(this.pusher.pushes).hasSize(1);
            // given up at once, where its operator finds it and why
            SsfOutboxEntry dead = guarded.outboxAdministration().deadLetters(SsfOutboxKinds.PUSH, 10).get(0);
            assertThat(dead.lastError()).isEqualTo("the push endpoint is not allowed: not any more");
            assertThat(dead.attempts()).isEqualTo(1);

            // and pushed when it is queued anew after the endpoint is allowed again
            refusal.set(Optional.empty());
            guarded.outboxAdministration().retry(SsfOutboxKinds.PUSH, List.of(dead.id()));
            assertThat(this.pusher.pushes).hasSize(2);
        }
    }

    @Test
    void setIsGivenUpWhenEveryAttemptFailed() {
        createPushStream(null);
        this.pusher.result = new Result(Outcome.FAILED, 0, "down", null);
        publish();
        for (int attempt = 1; attempt < SsfOutboxBackoff.DEFAULT.maxAttempts(); attempt++) {
            this.clock.advance(SsfOutboxBackoff.DEFAULT.delayAfter(attempt));
            // a stream that changes wakes the delivery as a SET does
            this.transmitter.streamManagementService()
                .updateStream("receiver",
                        this.transmitter.streamReaderService().getStreams("receiver").get(0).streamId(),
                        SsfStreamRequest.builder().description("attempt " + attempt).build());
        }
        assertThat(this.pusher.pushes).hasSize(SsfOutboxBackoff.DEFAULT.maxAttempts());
        assertThat(outboxCounts()).containsOnly(Map.entry(SsfOutboxStatus.DEAD_LETTER, 1L));
    }

    @Test
    void receiverThatAsksForPatienceIsNotCountedAFailedAttempt() {
        SsfStreamConfiguration stream = createPushStream(null);
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.PUSH, this.transmitter.getIssuer(), stream.streamId());
        this.pusher.result = new Result(Outcome.FAILED, 429, "HTTP 429", null, Duration.ofSeconds(90));
        publish();
        SsfOutboxEntry waiting = this.outbox.findPending(owner, 10).get(0);
        assertThat(waiting.attempts()).isZero();
        assertThat(waiting.nextAttemptAt()).isEqualTo(this.clock.instant().plusSeconds(90));
        assertThat(waiting.lastError()).isEqualTo("HTTP 429");

        this.pusher.result = Result.accepted(202);
        this.clock.advance(Duration.ofSeconds(90));
        publish();
        assertThat(outboxCounts()).containsOnly(Map.entry(SsfOutboxStatus.DELIVERED, 2L));
    }

    @Test
    void setQueuedForAStreamThatIsGoneIsOrphaned() {
        SsfStreamConfiguration stream = createPushStream(null);
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.PUSH, this.transmitter.getIssuer(), stream.streamId());
        this.pusher.result = new Result(Outcome.FAILED, 0, "down", null);
        publish();
        SsfOutboxEntry entry = this.outbox.findPending(owner, 1).get(0);
        assertThat(entry.container()).isEqualTo("receiver");
        // the stream goes without the delivery hearing of it, as when a store is changed
        // from outside
        SsfPushDeliveryHandler handler = new SsfPushDeliveryHandler(new InMemorySsfStreamStore(), this.pusher);
        assertThat(handler.prepare(entry).execute().outcome()).isEqualTo(SsfOutboxOutcome.ORPHANED);
    }

    /**
     * The handler alone, as an application may use it: a SET whose stream is polled by
     * now is put off and whoever is to hand it over is told of the stream; it is not
     * given up, as it is one of the stream still.
     */
    @Test
    void setQueuedForAStreamThatIsPolledNowIsPutOffAndNotGivenUp() {
        SsfStreamConfiguration stream = createPushStream(null);
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.PUSH, this.transmitter.getIssuer(), stream.streamId());
        this.pusher.result = new Result(Outcome.FAILED, 0, "down", null);
        publish();
        SsfOutboxEntry entry = this.outbox.findPending(owner, 1).get(0);
        // the stream is polled without the delivery hearing of it
        InMemorySsfStreamStore streams = new InMemorySsfStreamStore();
        SsfStreamRequest request = SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null);
        Map<String, Object> configuration = new java.util.LinkedHashMap<>(request.claims());
        configuration.put("stream_id", stream.streamId());
        configuration.put("iss", this.transmitter.getIssuer());
        configuration.put("aud", "receiver");
        org.easyssf.transmitter.stream.SsfEventStream polled = org.easyssf.transmitter.stream.SsfEventStream
            .builder("receiver")
            .configuration(SsfStreamConfiguration.from(configuration))
            .request(request)
            .metadata(org.easyssf.transmitter.stream.SsfStreamMetadata.createdAt(this.clock.instant()))
            .build();
        streams.save(polled);
        List<org.easyssf.transmitter.stream.SsfEventStream> told = new java.util.ArrayList<>();
        SsfPushDeliveryHandler handler = SsfPushDeliveryHandler.builder(streams, this.pusher)
            .noLongerPushed(told::add)
            .build();
        assertThat(handler.prepare(entry).execute().outcome()).isEqualTo(SsfOutboxOutcome.DEFER);
        assertThat(told).extracting(org.easyssf.transmitter.stream.SsfEventStream::streamId)
            .containsExactly(stream.streamId());
        // nobody to tell: put off all the same
        assertThat(new SsfPushDeliveryHandler(streams, this.pusher).prepare(entry).execute().outcome())
            .isEqualTo(SsfOutboxOutcome.DEFER);
    }

    /**
     * The hand-over may fail, a store that is away for a moment. That is no attempt to
     * push: with a single attempt allowed the SET would be given up without ever having
     * been pushed, and nothing would move it to the poll afterwards.
     */
    @Test
    void handOverThatFailsCostsNoAttempt() {
        SsfStreamConfiguration stream = createPushStream(null);
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.PUSH, this.transmitter.getIssuer(), stream.streamId());
        this.pusher.result = new Result(Outcome.FAILED, 0, "down", null);
        publish();
        SsfOutboxEntry entry = this.outbox.findPending(owner, 1).get(0);
        InMemorySsfStreamStore streams = new InMemorySsfStreamStore();
        SsfStreamRequest request = SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null);
        Map<String, Object> configuration = new java.util.LinkedHashMap<>(request.claims());
        configuration.put("stream_id", stream.streamId());
        configuration.put("iss", this.transmitter.getIssuer());
        configuration.put("aud", "receiver");
        streams.save(org.easyssf.transmitter.stream.SsfEventStream.builder("receiver")
            .configuration(SsfStreamConfiguration.from(configuration))
            .request(request)
            .metadata(org.easyssf.transmitter.stream.SsfStreamMetadata.createdAt(this.clock.instant()))
            .build());
        SsfPushDeliveryHandler handler = SsfPushDeliveryHandler.builder(streams, this.pusher)
            .noLongerPushed((polled) -> {
                throw new IllegalStateException("jdbc:postgresql://db.internal/outbox is away");
            })
            .build();
        org.easyssf.transmitter.outbox.SsfOutboxResult result = handler.prepare(entry).execute();
        assertThat(result.outcome()).isEqualTo(SsfOutboxOutcome.DEFER);
        assertThat(result.message()).contains(IllegalStateException.class.getName()).doesNotContain("db.internal");
    }

    /**
     * After a push that failed the handler looks at the stream once more, as it may be
     * polled by now. If the stream cannot be read, the attempt is not counted: it might
     * be the last one of a SET that is to be fetched.
     */
    @Test
    void failedPushOfAStreamThatCannotBeReadAfterwardsCostsNoAttempt() {
        SsfStreamConfiguration stream = createPushStream(null);
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.PUSH, this.transmitter.getIssuer(), stream.streamId());
        this.pusher.result = new Result(Outcome.FAILED, 0, "down", null);
        publish();
        SsfOutboxEntry entry = this.outbox.findPending(owner, 1).get(0);
        org.easyssf.transmitter.stream.SsfEventStream pushed = this.transmitter.streamReaderService()
            .getEventStream("receiver", stream.streamId());
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        InMemorySsfStreamStore streams = new InMemorySsfStreamStore() {
            @Override
            public Optional<org.easyssf.transmitter.stream.SsfEventStream> find(String issuer, String streamId) {
                if (reads.incrementAndGet() > 1) {
                    throw new IllegalStateException("jdbc:postgresql://db.internal/streams is away");
                }
                return super.find(issuer, streamId);
            }
        };
        streams.save(pushed);
        org.easyssf.transmitter.outbox.SsfOutboxResult result = SsfPushDeliveryHandler.builder(streams, this.pusher)
            .build()
            .prepare(entry)
            .execute();
        assertThat(reads).hasValue(2);
        assertThat(result.outcome()).isEqualTo(SsfOutboxOutcome.DEFER);
        assertThat(result.message()).contains(IllegalStateException.class.getName()).doesNotContain("db.internal");
    }

    @Test
    void streamThatBecomesPushedGetsWhatWaited() {
        SsfStreamConfiguration stream = this.transmitter.streamManagementService()
            .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        publish();
        assertThat(this.pusher.pushes).isEmpty();
        this.transmitter.streamManagementService()
            .updateStream("receiver", stream.streamId(),
                    SsfStreamRequest.builder().delivery(SsfStreamDelivery.push(ENDPOINT)).build());
        assertThat(this.pusher.pushes).hasSize(1);
    }

    /**
     * A publisher reads its stream, and before its SET is queued the stream is disabled
     * and enabled again: the SET is of before the stream was disabled, which its
     * generation tells, and is not pushed.
     */
    @Test
    void setOfAPublisherThatReadItsStreamBeforeItWasDisabledIsNotPushedLater() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Runnable> beforeQueued = new java.util.concurrent.atomic.AtomicReference<>();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public java.util.Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                return super.enqueueIfAbsent(entry);
            }
        };
        RecordingSetPusher pusher = new RecordingSetPusher();
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder("https://other.example").build(), signer)
            .outboxStore(outbox)
            .pusher(pusher)
            .pushExecutor(Runnable::run)
            .build()) {
            String streamId = transmitter.streamManagementService()
                .createStream("receiver", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null))
                .streamId();
            beforeQueued.set(() -> {
                transmitter.streamManagementService()
                    .updateStatus("receiver", streamId, SsfStreamStatus.DISABLED, null);
                transmitter.streamManagementService().updateStatus("receiver", streamId, SsfStreamStatus.ENABLED, null);
            });
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(pusher.pushes).isEmpty();
            assertThat(outbox.countByStatus(SsfOutboxKinds.PUSH, transmitter.getIssuer()))
                .doesNotContainKeys(SsfOutboxStatus.PENDING, SsfOutboxStatus.DELIVERED);

            String now = transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER).get(0);
            assertThat(pusher.pushes).hasSize(1);
            assertThat(jti(pusher.pushes.get(0))).isEqualTo(now);
        }
    }

    /**
     * A SET is published in a transaction for a stream that is pushed to, and before the
     * transaction commits the receiver has its stream polled. The change does not see the
     * SET, and after the commit the drainer may come to it before the look at what became
     * of the stream does. The SET is one of the stream all the same: it is to be had with
     * a poll, and not given up.
     */
    @Test
    void setQueuedForAStreamThatIsPolledByTheTimeItIsPushedGoesToThePoll() {
        java.util.concurrent.atomic.AtomicReference<Runnable> beforeQueued = new java.util.concurrent.atomic.AtomicReference<>();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public java.util.Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                // before the SET is there: what changes the stream does not see it
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                return super.enqueueIfAbsent(entry);
            }
        };
        List<Runnable> afterCommit = new java.util.ArrayList<>();
        RecordingSetPusher pusher = new RecordingSetPusher();
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder("https://other.example").build(), signer)
            .outboxStore(outbox)
            .pusher(pusher)
            .pushExecutor(Runnable::run)
            .afterCommit(afterCommit::add)
            .build()) {
            String streamId = transmitter.streamManagementService()
                .createStream("receiver", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null))
                .streamId();
            afterCommit.clear();
            beforeQueued.set(() -> transmitter.streamManagementService()
                .updateStream("receiver", streamId,
                        SsfStreamRequest.builder().delivery(SsfStreamDelivery.poll()).build()));
            String jti = transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER).get(0);
            // the commit: the drainer first, then the look at the stream
            List.copyOf(afterCommit).forEach(Runnable::run);

            assertThat(pusher.pushes).isEmpty();
            assertThat(outbox.countByStatus(SsfOutboxKinds.PUSH, transmitter.getIssuer()))
                .doesNotContainKey(SsfOutboxStatus.DEAD_LETTER);
            Map<String, Object> polled = transmitter.pollService()
                .poll("receiver", streamId, Map.of("maxEvents", 10, "returnImmediately", true));
            assertThat(((Map<?, ?>) polled.get("sets")).keySet()).hasToString("[" + jti + "]");
        }
    }

    @Test
    void failedHandOverDoesNotSpendTheLastPushAttempt() {
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        var failNextMove = new java.util.concurrent.atomic.AtomicBoolean();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public int handOver(SsfOutboxOwner owner, String kind) {
                if (SsfOutboxKinds.POLL.equals(kind) && failNextMove.getAndSet(false)) {
                    throw new IllegalStateException("temporary store failure");
                }
                return super.handOver(owner, kind);
            }

            @Override
            public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                // before the SET is there: what changes the stream does not see it
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                return super.enqueueIfAbsent(entry);
            }
        };
        List<Runnable> afterCommit = new ArrayList<>();
        RecordingSetPusher pusher = new RecordingSetPusher();
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder("https://other.example").build(), signer)
            .outboxStore(outbox)
            .pushSettings(org.easyssf.transmitter.outbox.SsfOutboxSettings.builder(SsfOutboxKinds.PUSH)
                .interval(null)
                .backoff(new SsfOutboxBackoff(1, List.of(Duration.ofSeconds(1))))
                .build())
            .pusher(pusher)
            .pushExecutor(Runnable::run)
            .afterCommit(afterCommit::add)
            .build()) {
            String streamId = transmitter.streamManagementService()
                .createStream("receiver", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null))
                .streamId();
            afterCommit.clear();
            beforeQueued.set(() -> transmitter.streamManagementService()
                .updateStream("receiver", streamId,
                        SsfStreamRequest.builder().delivery(SsfStreamDelivery.poll()).build()));
            String jti = transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER).get(0);
            // the commit: the drainer first, then the look at the stream
            failNextMove.set(true);
            List.copyOf(afterCommit).forEach(Runnable::run);
            assertThat(failNextMove.get()).isFalse();
            // The store is back. Reconcile synchronously even if the background check has
            // yet to run.
            transmitter.streamManagementService()
                .updateStream("receiver", streamId, SsfStreamRequest.builder().description("reconcile").build());

            assertThat(pusher.pushes).isEmpty();
            assertThat(outbox.countByStatus(SsfOutboxKinds.PUSH, transmitter.getIssuer()))
                .doesNotContainKey(SsfOutboxStatus.DEAD_LETTER);
            Map<String, Object> polled = transmitter.pollService()
                .poll("receiver", streamId, Map.of("maxEvents", 10, "returnImmediately", true));
            assertThat(((Map<?, ?>) polled.get("sets")).keySet()).hasToString("[" + jti + "]");
        }
    }

    @Test
    void setQueuedInATransactionIsPushedWhenTheTransactionHasCommitted() {
        List<Runnable> afterCommit = new java.util.ArrayList<>();
        RecordingSetPusher pusher = new RecordingSetPusher();
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder("https://other.example").build(), signer)
            .pusher(pusher)
            .pushExecutor(Runnable::run)
            // stands for a transaction: what is to happen after its commit is kept
            .afterCommit(afterCommit::add)
            .build()) {
            transmitter.streamManagementService()
                .createStream("receiver", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            // not before the commit: the SET is not there for the drainer yet
            assertThat(pusher.pushes).isEmpty();
            // the push, and the look at what became of the stream meanwhile
            assertThat(afterCommit).hasSize(2);
            afterCommit.forEach(Runnable::run);
            assertThat(pusher.pushes).hasSize(1);
        }
    }

    @Test
    void dispatcherOfTheApplicationIsUsedAndStaysItsOwn() {
        InMemorySsfStreamStore streamStore = new InMemorySsfStreamStore();
        InMemorySsfOutboxStore outboxStore = new InMemorySsfOutboxStore();
        RecordingSetPusher pusher = new RecordingSetPusher();
        List<String> dispatched = new java.util.ArrayList<>();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        SsfTransmitterSettings settings = SsfTransmitterSettings.builder("https://other.example").build();
        // a dispatcher of the application's own: here one that notes what it dispatches
        SsfEventDispatcher dispatcher = new SsfEventDispatcher(SsfEventDispatcher.builder(settings.issuer(), signer)
            .streamStore(streamStore)
            .outboxStore(outboxStore)
            .pusher(pusher)
            .pushExecutor(Runnable::run)) {
            @Override
            public List<String> dispatch(String eventType, SsfSubject subject, Map<String, Object> payload) {
                dispatched.add(eventType);
                return super.dispatch(eventType, subject, payload);
            }
        };
        SsfTransmitter transmitter = SsfTransmitter.builder(settings, signer)
            .streamStore(streamStore)
            .outboxStore(outboxStore)
            .dispatcher(dispatcher)
            .build();
        try {
            transmitter.streamManagementService()
                .createStream("receiver", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
            assertThat(transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
            assertThat(dispatched).hasSize(1);
            assertThat(pusher.pushes).hasSize(1);

            // closing the transmitter leaves a dispatcher it was given alone
            transmitter.close();
            assertThat(dispatcher.dispatch("CaepSessionRevoked", USER, null)).hasSize(1);
            assertThat(pusher.pushes).hasSize(2);
        }
        finally {
            dispatcher.close();
            executor.shutdown();
        }
    }

}
