package org.easyssf.transmitter;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.transmitter.contract.TestClock;
import org.easyssf.transmitter.delivery.push.SsfHttpSetPusher;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Outcome;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Result;
import org.easyssf.transmitter.observation.MicrometerSsfTransmitterObservations;
import org.easyssf.transmitter.observation.SsfTransmitterObservations;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxBackoff;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.junit.jupiter.api.Test;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.ReceiverContext;
import io.micrometer.observation.transport.SenderContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * What a tracer is told of an event on its way through a transmitter, and how a push is
 * linked to the publication it comes from.
 */
class SsfTransmitterObservationsTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private static final SsfCaepEvent REVOKED = SsfCaepEvent.of("CaepSessionRevoked", null);

    /**
     * Stands for the handler of a tracer: gives every span that is sent from a name of
     * its own, as a propagator writes a {@code traceparent}, and notes what a span that
     * receives was handed.
     */
    private static final class Tracer implements ObservationHandler<Observation.Context> {

        private final List<String> spans = new CopyOnWriteArrayList<>();

        private final AtomicInteger ids = new AtomicInteger();

        @Override
        public boolean supportsContext(Observation.Context context) {
            return true;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void onStart(Observation.Context context) {
            if (context instanceof SenderContext<?> sender) {
                ((SenderContext<Object>) sender).getSetter()
                    .set(sender.getCarrier(), "traceparent", "span-" + this.ids.incrementAndGet());
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public void onStop(Observation.Context context) {
            String span = context.getName() + " "
                    + context.getLowCardinalityKeyValues()
                        .stream()
                        .map((keyValue) -> keyValue.getKey() + "=" + keyValue.getValue())
                        .toList();
            if (context instanceof ReceiverContext<?> receiver) {
                span += " parent="
                        + ((ReceiverContext<Object>) receiver).getGetter().get(receiver.getCarrier(), "traceparent");
            }
            if (context.getError() != null) {
                span += " error=" + context.getError().getMessage();
            }
            this.spans.add(span);
        }

    }

    private final Tracer tracer = new Tracer();

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    private final TestClock clock = new TestClock();

    private final InMemorySsfStreamStore streams = new InMemorySsfStreamStore();

    private final InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore(this.clock);

    private SsfTransmitter transmitter(SsfTransmitterObservations observations) {
        return SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .streamStore(this.streams)
            .outboxStore(this.outbox)
            .observations(observations)
            .clock(this.clock)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build();
    }

    private SsfTransmitterObservations micrometer() {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(this.tracer);
        return new MicrometerSsfTransmitterObservations(registry);
    }

    private static SsfStreamConfiguration pushStream(SsfTransmitter transmitter) {
        return transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
    }

    private List<SsfOutboxEntry> entries(SsfTransmitter transmitter, SsfOutboxStatus status) {
        return transmitter.outboxAdministration().entries(SsfOutboxKinds.PUSH, status, 10);
    }

    @Test
    void nothingIsKeptWithASetWhenNothingIsTraced() {
        try (SsfTransmitter transmitter = transmitter(SsfTransmitterObservations.NOOP)) {
            pushStream(transmitter);
            transmitter.publish(REVOKED, USER);
            assertThat(this.pusher.pushes).hasSize(1);
            assertThat(entries(transmitter, SsfOutboxStatus.DELIVERED).get(0).metadata()).isNull();
        }
        // nor with a registry nobody listens to
        try (SsfTransmitter transmitter = transmitter(
                new MicrometerSsfTransmitterObservations(ObservationRegistry.NOOP))) {
            transmitter.publish(REVOKED, USER);
            assertThat(entries(transmitter, SsfOutboxStatus.DELIVERED)).allMatch((entry) -> entry.metadata() == null);
        }
    }

    /**
     * A transmitter that pushes over HTTP to a receiver that notes the headers it gets.
     */
    private SsfTransmitter pushingTo(List<Map<String, String>> received, SsfTransmitterObservations observations,
            SsfReceiverRegistration... registrations) {
        SsfReceiverRegistrationStore known = new InMemorySsfReceiverRegistrationStore();
        for (SsfReceiverRegistration registration : registrations) {
            known.save(ISSUER, registration);
        }
        return SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .receiverRegistrationStore(known)
            .observations(observations)
            .pusher(new SsfHttpSetPusher((request) -> {
                received.add(request.headers());
                return new SsfHttpResponse(202, Map.of(), "");
            }))
            .pushExecutor(Runnable::run)
            .build();
    }

    @Test
    void receiverThatDidNotAgreeIsToldNothingOfATrace() {
        List<Map<String, String>> received = new CopyOnWriteArrayList<>();
        // not registered, registered without a word on it, and registered with a no
        try (SsfTransmitter transmitter = pushingTo(received, micrometer(),
                SsfReceiverRegistration.builder("globex").build(),
                SsfReceiverRegistration.builder("initech").tracePropagation(false).build())) {
            for (String receiver : List.of("acme", "globex", "initech")) {
                transmitter.streamManagementService()
                    .createStream(receiver, SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
            }
            transmitter.publish(REVOKED, USER);
            assertThat(received).hasSize(3)
                .allSatisfy((headers) -> assertThat(headers).doesNotContainKey("traceparent"));
            assertThat(this.tracer.spans)
                .noneMatch((span) -> span.startsWith(MicrometerSsfTransmitterObservations.SEND));
        }
    }

    @Test
    void pushCarriesTheTraceContextWhereTheRegistrationOfTheReceiverSaysSo() {
        List<Map<String, String>> received = new CopyOnWriteArrayList<>();
        try (SsfTransmitter transmitter = pushingTo(received, micrometer(),
                SsfReceiverRegistration.builder("acme").tracePropagation(true).build())) {
            transmitter.streamManagementService()
                .createStream("acme",
                        SsfStreamRequest.push(ENDPOINT, "Bearer s3cret", List.of("CaepSessionRevoked"), null));
            this.tracer.spans.clear();
            transmitter.publish(REVOKED, USER);
            // the context of the span around the request, not of the one that queued
            assertThat(received).hasSize(1);
            assertThat(received.get(0)).containsEntry("traceparent", "span-2")
                .containsEntry("Authorization", "Bearer s3cret");
            assertThat(this.tracer.spans).containsExactly(
                    "easyssf.transmitter.enqueue [event=CaepSessionRevoked, outcome=queued, receiver=acme]",
                    "easyssf.transmitter.send [event=CaepSessionRevoked, receiver=acme]",
                    "easyssf.transmitter.deliver [event=CaepSessionRevoked, outcome=delivered, receiver=acme]"
                            + " parent=span-1",
                    "easyssf.transmitter.publish [event=CaepSessionRevoked]");
        }
        // and nothing where nothing is traced
        received.clear();
        try (SsfTransmitter transmitter = pushingTo(received, SsfTransmitterObservations.NOOP,
                SsfReceiverRegistration.builder("acme").tracePropagation(true).build())) {
            transmitter.streamManagementService()
                .createStream("acme", SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
            transmitter.publish(REVOKED, USER);
            assertThat(received).hasSize(1);
            assertThat(received.get(0)).doesNotContainKey("traceparent");
        }
    }

    @Test
    void publicationThatFailsIsObservedWithItsErrorAndThrownOn() {
        SsfTransmitterObservations observations = micrometer();
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .observations(observations)
            .eventFilter((stream, eventType, subject) -> {
                throw new IllegalStateException("no filter today");
            })
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build()) {
            pushStream(transmitter);
            assertThatIllegalStateException().isThrownBy(() -> transmitter.publish(REVOKED, USER))
                .withMessage("no filter today");
            assertThat(this.tracer.spans).last()
                .asString()
                .startsWith("easyssf.transmitter.publish")
                .endsWith("error=no filter today");
        }
    }

    @Test
    void pushIsLinkedToThePublicationAcrossTheOutbox() throws Exception {
        this.pusher.result = new Result(Outcome.FAILED, 503, "HTTP 503", null);
        try (SsfTransmitter transmitter = transmitter(micrometer())) {
            pushStream(transmitter);
            // the stream is new: its spans are not what this is about
            this.tracer.spans.clear();
            transmitter.publish(REVOKED, USER);
            // looked at here: a transmitter that starts has what waits for its streams
            // pushed by itself, and may be done before anybody looks
            SsfOutboxEntry waiting = entries(transmitter, SsfOutboxStatus.PENDING).get(0);
            assertThat(waiting.metadata()).isEqualTo("{\"trace\":{\"traceparent\":\"span-1\"}}");
        }
        // the SET is queued with what links it, and its first push failed
        String queued = "easyssf.transmitter.enqueue [event=CaepSessionRevoked, outcome=queued, receiver=acme]";
        String failed = "easyssf.transmitter.deliver [event=CaepSessionRevoked, outcome=retry, receiver=acme]"
                + " parent=span-1";
        assertThat(this.tracer.spans).containsExactly(queued, failed,
                "easyssf.transmitter.publish [event=CaepSessionRevoked]");

        // later, on another node: the same parent, from what the outbox kept
        this.tracer.spans.clear();
        this.pusher.result = Result.accepted(202);
        this.clock.advance(SsfOutboxBackoff.DEFAULT.delayAfter(1));
        try (SsfTransmitter other = transmitter(micrometer())) {
            other.outboxAdministration().retry(SsfOutboxKinds.PUSH, List.of());
            other.streamManagementService()
                .updateStream("acme", this.streams.findAll(ISSUER).get(0).streamId(),
                        SsfStreamRequest.builder().description("wakes the delivery").build());
            // pushed by this thread, or by the one that puts the streams right at the
            // start
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (entries(other, SsfOutboxStatus.DELIVERED).isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(this.pusher.pushes).hasSize(2);
        }
        assertThat(this.tracer.spans)
            .contains("easyssf.transmitter.deliver [event=CaepSessionRevoked, outcome=delivered, receiver=acme]"
                    + " parent=span-1");
    }

    @Test
    void tracerOfAnotherKindIsToldTheSameWithoutMicrometer() {
        List<String> told = new CopyOnWriteArrayList<>();
        SsfTransmitterObservations observations = new SsfTransmitterObservations() {

            @Override
            public <T> T publish(Publication publication, Supplier<T> action) {
                told.add("publish " + SsfEventTypes.aliasOf(publication.eventType()) + " of " + publication.issuer());
                T result = action.get();
                told.add("published");
                return result;
            }

            @Override
            public boolean queued(QueuedSet set, Predicate<Map<String, String>> store) {
                told.add("queued for " + set.receiver());
                return store.test(Map.of("traceparent", "00-" + set.jti()));
            }

            @Override
            public <T> T push(QueuedSet set, Map<String, String> carried, Supplier<T> action,
                    Function<? super T, String> outcome) {
                T result = action.get();
                told.add("pushed to " + set.receiver() + " with "
                        + carried.equals(Map.of("traceparent", "00-" + set.jti())) + ": " + outcome.apply(result));
                return result;
            }

        };
        try (SsfTransmitter transmitter = transmitter(observations)) {
            SsfStreamConfiguration stream = pushStream(transmitter);
            transmitter.publish(REVOKED, USER);
            assertThat(told).containsExactly("publish CaepSessionRevoked of " + ISSUER, "queued for acme",
                    "pushed to acme with true: delivered", "published");

            // a SET about the stream itself is queued and pushed without a publication
            told.clear();
            transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "state");
            assertThat(told).containsExactly("queued for acme", "pushed to acme with true: delivered");
        }
    }

}
