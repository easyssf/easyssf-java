package org.easyssf.transmitter;

import java.net.URI;
import java.util.List;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.delivery.SsfSetPusher.Outcome;
import org.easyssf.transmitter.delivery.SsfSetPusher.Result;
import org.easyssf.transmitter.metadata.DefaultSsfTransmitterMetadataProvider;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

    private final SsfTransmitter transmitter = new SsfTransmitter(
            new DefaultSsfTransmitterMetadataProvider("https://transmitter.example"), signer);

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    @BeforeEach
    void setUp() {
        this.transmitter.setPusher(this.pusher);
        this.transmitter.setPushExecutor(Runnable::run);
    }

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    private SsfStreamConfiguration createPushStream(String authorizationHeader) {
        return this.transmitter.createStream("receiver",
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
        this.transmitter.updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        publish();
        this.transmitter.requestVerification("receiver", stream.streamId(), "abc");
        assertThat(this.pusher.pushes).isEmpty();

        // what was held is pushed once the stream is enabled again
        this.transmitter.updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(this.pusher.pushes).hasSize(2);
    }

    @Test
    void nothingIsPushedToADisabledStream() {
        SsfStreamConfiguration stream = createPushStream(null);
        this.transmitter.updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.transmitter.requestVerification("receiver", stream.streamId(), "abc");
        this.transmitter.updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(this.pusher.pushes).isEmpty();
    }

    @Test
    void nothingIsPushedAfterTheStreamWasDeleted() {
        SsfStreamConfiguration stream = createPushStream(null);
        this.pusher.result = new Result(Outcome.FAILED, 0, "down", null);
        publish();
        this.transmitter.deleteStream("receiver", stream.streamId());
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
        SsfStreamConfiguration stream = this.transmitter.createStream("receiver",
                SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        publish();
        assertThat(this.pusher.pushes).isEmpty();
        this.transmitter.updateStream("receiver", stream.streamId(),
                SsfStreamRequest.builder().delivery(SsfStreamDelivery.push(ENDPOINT)).build());
        assertThat(this.pusher.pushes).hasSize(1);
    }

}
