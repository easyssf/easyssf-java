package org.easyssf.transmitter;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.delivery.InMemorySsfEventQueue;
import org.easyssf.transmitter.delivery.SsfEventDispatcher;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Outcome;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Result;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Push delivery (RFC 8935) against a receiver that accepts, refuses and fails. The pushes
 * run on the calling thread.
 */
class SsfPushDeliveryTests {

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder("https://transmitter.example").build(), signer)
        .pusher(this.pusher)
        .pushExecutor(Runnable::run)
        .build();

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
        String accepted = publish();
        assertThat(this.pusher.pushes).hasSize(2);
        assertThat(jti(this.pusher.pushes.get(0))).isEqualTo(refused);
        assertThat(jti(this.pusher.pushes.get(1))).isEqualTo(accepted);
    }

    @Test
    void setThatCouldNotBePushedIsSentFirstTheNextTime() throws Exception {
        createPushStream(null);
        this.pusher.result = new Result(Outcome.FAILED, 503, "HTTP 503", null);
        String first = publish();
        assertThat(this.pusher.pushes).hasSize(1);

        this.pusher.result = Result.accepted(202);
        String second = publish();
        assertThat(this.pusher.pushes).hasSize(3);
        assertThat(jti(this.pusher.pushes.get(1))).isEqualTo(first);
        assertThat(jti(this.pusher.pushes.get(2))).isEqualTo(second);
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

    @Test
    void dispatcherOfTheApplicationIsUsedAndStaysItsOwn() {
        InMemorySsfStreamStore streamStore = new InMemorySsfStreamStore();
        InMemorySsfEventQueue eventQueue = new InMemorySsfEventQueue();
        RecordingSetPusher pusher = new RecordingSetPusher();
        List<String> dispatched = new java.util.ArrayList<>();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        SsfTransmitterSettings settings = SsfTransmitterSettings.builder("https://other.example").build();
        // a dispatcher of the application's own: here one that notes what it dispatches
        SsfEventDispatcher dispatcher = new SsfEventDispatcher(SsfEventDispatcher.builder(settings.issuer(), signer)
            .streamStore(streamStore)
            .eventQueue(eventQueue)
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
            .eventQueue(eventQueue)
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
