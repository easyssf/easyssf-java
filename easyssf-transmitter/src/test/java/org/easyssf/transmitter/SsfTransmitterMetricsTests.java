package org.easyssf.transmitter;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.contract.TestClock;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Outcome;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Result;
import org.easyssf.transmitter.metrics.MicrometerSsfTransmitterMetrics;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxBackoff;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxListener;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.outbox.SsfOutboxSettings;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * What a transmitter records with Micrometer. The pushes run on the calling thread and
 * time passes when a test says so.
 */
class SsfTransmitterMetricsTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private final MeterRegistry registry = new SimpleMeterRegistry();

    private final MicrometerSsfTransmitterMetrics metrics = new MicrometerSsfTransmitterMetrics(this.registry);

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    private final TestClock clock = new TestClock();

    private SsfTransmitter transmitter;

    /**
     * What the listener of the outbox was told was given up: the SET and the cause.
     */
    private final List<String> givenUp = new CopyOnWriteArrayList<>();

    private SsfTransmitter transmitter() {
        this.metrics.setOutboxCountsMaxAge(Duration.ZERO);
        this.transmitter = SsfTransmitter
            // the test asks for verifications in quick succession
            .builder(SsfTransmitterSettings.builder(ISSUER).minVerificationInterval(Duration.ZERO).build(), signer)
            .metrics(this.metrics)
            .outboxListener(new SsfOutboxListener() {
                @Override
                public void onDeadLetter(SsfOutboxEntry entry, DeadLetterCause cause, String reason) {
                    SsfTransmitterMetricsTests.this.givenUp
                        .add(entry.correlationId() + " " + cause + " " + entry.deadLetterCause());
                }
            })
            .pushSettings(SsfOutboxSettings.builder(SsfOutboxKinds.PUSH)
                .backoff(new SsfOutboxBackoff(2, List.of(Duration.ofSeconds(1))))
                .build())
            .clock(this.clock)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build();
        return this.transmitter;
    }

    @AfterEach
    void close() {
        if (this.transmitter != null) {
            this.transmitter.close();
        }
    }

    private double count(String meter, String... tags) {
        return this.registry.get("easyssf.transmitter." + meter).tags(tags).counter().count();
    }

    private double entries(String delivery, String status) {
        return this.registry.get("easyssf.transmitter.outbox.entries")
            .tags("transmitter", ISSUER, "delivery", delivery, "status", status)
            .gauge()
            .value();
    }

    @Test
    void streamsThatGetNoEventAreCountedByReason() {
        SsfTransmitter transmitter = transmitter();
        transmitter.streamManagementService()
            .createStream("other", SsfStreamRequest.poll(List.of("CaepCredentialChange"), null));
        SsfStreamConfiguration disabled = transmitter.streamManagementService()
            .createStream("disabled", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        transmitter.streamManagementService()
            .updateStatus("disabled", disabled.streamId(), SsfStreamStatus.DISABLED, null);
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);

        assertThat(count("events.suppressed", "receiver", "other", "reason", "event_not_requested")).isEqualTo(1);
        assertThat(count("events.suppressed", "receiver", "disabled", "reason", "stream_disabled")).isEqualTo(1);
        assertThat(this.registry.find("easyssf.transmitter.events").counter()).isNull();
    }

    @Test
    void eventWhoseSetIsTooLargeIsCountedAndNotAsQueued() {
        SsfTransmitter transmitter = transmitter();
        transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        Map<String, Object> large = Map.of("reason_admin", Map.of("en", "x".repeat(70_000)));
        assertThatIllegalArgumentException().isThrownBy(() -> transmitter.publish("CaepSessionRevoked", USER, large));
        assertThat(count("events.suppressed", "receiver", "acme", "reason", "too_large")).isEqualTo(1);
        assertThat(this.registry.find("easyssf.transmitter.events").counter()).isNull();
    }

    @Test
    void eventPublishedTwiceAtTheSameMomentUnderItsKeyIsCountedOnce() {
        // an outbox that is asked before the other publish stored its SET: it has none
        SsfOutboxStore outbox = new InMemorySsfOutboxStore(this.clock) {
            @Override
            public Optional<SsfOutboxEntry> find(SsfOutboxOwner owner, String correlationId) {
                return Optional.empty();
            }
        };
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .metrics(this.metrics)
            .outboxStore(outbox)
            .clock(this.clock)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build();
        this.transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        List<String> first = this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER, "logout-1");
        List<String> second = this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER, "logout-1");
        assertThat(second).isEqualTo(first).hasSize(1);
        assertThat(count("events", "receiver", "acme", "event", "CaepSessionRevoked")).isEqualTo(1);
        assertThat(count("events.suppressed", "receiver", "acme", "reason", "duplicate")).isEqualTo(1);
    }

    @Test
    void eventPublishedAgainUnderItsKeyIsCountedOnce() {
        SsfTransmitter transmitter = transmitter();
        transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER, "logout-4711");
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER, "logout-4711");
        assertThat(count("events", "receiver", "acme", "event", "CaepSessionRevoked")).isEqualTo(1);
        assertThat(count("events.suppressed", "receiver", "acme", "reason", "duplicate")).isEqualTo(1);
    }

    @Test
    void pushesAreCountedAndTimedByOutcome() {
        SsfTransmitter transmitter = transmitter();
        SsfStreamConfiguration stream = transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        assertThat(count("events", "transmitter", ISSUER, "receiver", "acme", "delivery", "push", "event",
                "CaepSessionRevoked"))
            .isEqualTo(1);
        assertThat(this.registry.get("easyssf.transmitter.push")
            .tags("receiver", "acme", "outcome", "delivered")
            .timer()
            .count()).isEqualTo(1);
        assertThat(entries("push", "delivered")).isEqualTo(1);

        transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "state");
        assertThat(count("verifications", "receiver", "acme")).isEqualTo(1);

        // refused once, then down until the attempts are used up
        this.pusher.result = new Result(Outcome.REFUSED, 400, "invalid_request", null);
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        assertThat(count("dead.letters", "receiver", "acme", "delivery", "push", "cause", "handler")).isEqualTo(1);

        this.pusher.result = new Result(Outcome.FAILED, 503, "HTTP 503", null);
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        assertThat(entries("push", "pending")).isEqualTo(1);
        this.clock.advance(Duration.ofSeconds(1));
        transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "again");
        assertThat(this.registry.get("easyssf.transmitter.push")
            .tags("receiver", "acme", "outcome", "retry")
            .timer()
            .count()).isGreaterThanOrEqualTo(2);
        assertThat(count("dead.letters", "receiver", "acme", "delivery", "push", "cause", "attempts_exhausted"))
            .isEqualTo(1);
        assertThat(entries("push", "dead_letter")).isEqualTo(2);
    }

    @Test
    void pollsAreCountedWithWhatTheyFetchAndSettle() {
        SsfTransmitter transmitter = transmitter();
        SsfStreamConfiguration stream = transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        String first = transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER).get(0);
        String second = transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER).get(0);
        assertThat(entries("poll", "pending")).isEqualTo(2);

        transmitter.pollService().poll("acme", stream.streamId(), Map.of());
        transmitter.pollService()
            .poll("acme", stream.streamId(),
                    Map.of("ack", List.of(first, "unknown"), "setErrs", Map.of(second, Map.of("err", "invalid_key"))));
        assertThat(count("poll.requests", "receiver", "acme")).isEqualTo(2);
        assertThat(count("poll.served", "receiver", "acme")).isEqualTo(2);
        // what the receiver names without having it is not counted
        assertThat(count("poll.acknowledged", "receiver", "acme")).isEqualTo(1);
        assertThat(count("poll.rejected", "receiver", "acme")).isEqualTo(1);
        // and what the receiver refused is a dead letter like any other
        assertThat(count("dead.letters", "receiver", "acme", "delivery", "poll", "cause", "receiver_error"))
            .isEqualTo(1);
        // the listener hears of it with the entry as it is stored
        assertThat(this.givenUp).containsExactly(second + " RECEIVER_ERROR RECEIVER_ERROR");
        assertThat(entries("poll", "pending")).isZero();
    }

    @Test
    void gaugesOfATransmitterGoWithIt() {
        transmitter().close();
        assertThat(this.registry.find("easyssf.transmitter.outbox.entries").gauges()).isEmpty();
    }

    @Test
    void transmitterIsLabelledAsTheApplicationSays() {
        this.metrics.setTransmitterLabels((issuer) -> "acme-tenant");
        SsfTransmitter transmitter = transmitter();
        transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        assertThat(count("events", "transmitter", "acme-tenant")).isEqualTo(1);
    }

}
