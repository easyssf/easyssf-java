package org.easyssf.transmitter;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamAdministrationService;
import org.easyssf.transmitter.stream.SsfTransmitterException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * What the application does with the streams of its transmitter, and the stream updated
 * event that tells a receiver of it (SSF 1.0, section 8.1.5). The pushes run on the
 * calling thread.
 */
class SsfStreamAdministrationTests {

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder("https://transmitter.example").build(), NimbusSsfSetSigner.generate())
        .pusher(this.pusher)
        .pushExecutor(Runnable::run)
        .build();

    private final SsfStreamAdministrationService administration = this.transmitter.streamAdministrationService();

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    private SsfStreamConfiguration pushStream(String receiver) {
        return this.transmitter.streamManagementService()
            .createStream(receiver, SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
    }

    private SsfStreamConfiguration pollStream(String receiver) {
        return this.transmitter.streamManagementService()
            .createStream(receiver, SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
    }

    private static JWTClaimsSet claims(String encodedSet) throws Exception {
        return SignedJWT.parse(encodedSet).getJWTClaimsSet();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> event(JWTClaimsSet claims, String eventType) {
        return (Map<String, Object>) ((Map<String, Object>) claims.getClaim("events")).get(eventType);
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> poll(String receiver, SsfStreamConfiguration stream) {
        return (Map<String, String>) this.transmitter.pollService()
            .poll(receiver, stream.streamId(), Map.of())
            .get("sets");
    }

    @Test
    void streamThatDoesNotExistIsRefused() {
        assertThatExceptionOfType(SsfTransmitterException.class)
            .isThrownBy(() -> this.administration.updateStatus("unknown", SsfStreamStatus.PAUSED, null))
            .satisfies((ex) -> assertThat(ex.getReason()).isEqualTo(SsfTransmitterException.Reason.NOT_FOUND));
        assertThatExceptionOfType(SsfTransmitterException.class)
            .isThrownBy(() -> this.administration.deleteStream("unknown"));
        assertThatExceptionOfType(SsfTransmitterException.class)
            .isThrownBy(() -> this.administration.sendVerification("unknown"));
        assertThat(this.administration.findEventStream("unknown")).isEmpty();
        assertThat(this.administration.findEventStream(null)).isEmpty();
    }

    @Test
    void statusThatIsNoneIsRefused() {
        SsfStreamConfiguration stream = pushStream("acme");
        assertThatExceptionOfType(SsfTransmitterException.class)
            .isThrownBy(() -> this.administration.updateStatus(stream.streamId(), "sleeping", null))
            .satisfies((ex) -> assertThat(ex.getReason()).isEqualTo(SsfTransmitterException.Reason.INVALID_REQUEST));
        assertThat(this.pusher.pushes).isEmpty();
    }

    @Test
    void receiverThatChangesItsStatusItselfIsNotTold() {
        SsfStreamConfiguration stream = pushStream("acme");
        this.transmitter.streamManagementService()
            .updateStatus("acme", stream.streamId(), SsfStreamStatus.PAUSED, null);
        this.transmitter.streamManagementService()
            .updateStatus("acme", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(this.pusher.pushes).isEmpty();
    }

    @Test
    void pausedStreamIsToldSoAndKeepsEverythingElse() throws Exception {
        SsfStreamConfiguration stream = pushStream("acme");
        SsfStreamStatus status = this.administration.updateStatus(stream.streamId(), SsfStreamStatus.PAUSED,
                "maintenance");
        assertThat(status.status()).isEqualTo(SsfStreamStatus.PAUSED);
        assertThat(this.transmitter.streamReaderService().getStatus("acme", stream.streamId()).reason())
            .isEqualTo("maintenance");

        // the one event a paused stream gets: about the stream, to its receiver
        assertThat(this.pusher.pushes).hasSize(1);
        JWTClaimsSet updated = claims(this.pusher.pushes.get(0).encodedSet());
        assertThat(event(updated, SsfEventTypes.SSF_STREAM_UPDATED)).containsEntry("status", "paused")
            .containsEntry("reason", "maintenance");
        assertThat(updated.getJSONObjectClaim("sub_id")).containsEntry("format", "opaque")
            .containsEntry("id", stream.streamId());
        assertThat(updated.getIssuer()).isEqualTo("https://transmitter.example");

        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        assertThat(this.pusher.pushes).hasSize(1);

        // enabled again: told so, and what waited goes out
        this.administration.updateStatus(stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(this.pusher.pushes).hasSize(3);
        List<String> types = new java.util.ArrayList<>();
        for (RecordingSetPusher.Push push : this.pusher.pushes.subList(1, 3)) {
            types.addAll(((Map<String, Object>) claims(push.encodedSet()).getClaim("events")).keySet());
        }
        assertThat(types).containsExactlyInAnyOrder(SsfEventTypes.SSF_STREAM_UPDATED,
                SsfEventTypes.CAEP_SESSION_REVOKED);
    }

    @Test
    void disabledStreamIsToldSoAndGetsNothingElse() throws Exception {
        SsfStreamConfiguration stream = pollStream("acme");
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.administration.updateStatus(stream.streamId(), SsfStreamStatus.DISABLED, "contract ended");
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);

        // what waited is dropped, what comes is not kept, and the receiver that fetches
        // learns why
        Map<String, String> sets = poll("acme", stream);
        assertThat(sets).hasSize(1);
        JWTClaimsSet updated = claims(sets.values().iterator().next());
        assertThat(event(updated, SsfEventTypes.SSF_STREAM_UPDATED)).containsEntry("status", "disabled")
            .containsEntry("reason", "contract ended");
    }

    @Test
    void streamThatHasTheStatusAlreadyIsLeftAlone() {
        SsfStreamConfiguration stream = pushStream("acme");
        this.administration.updateStatus(stream.streamId(), SsfStreamStatus.ENABLED, "nothing new");
        assertThat(this.pusher.pushes).isEmpty();
        this.administration.updateStatus(stream.streamId(), SsfStreamStatus.PAUSED, null);
        this.administration.updateStatus(stream.streamId(), SsfStreamStatus.PAUSED, null);
        assertThat(this.pusher.pushes).hasSize(1);
    }

    @Test
    void allStreamsAreSeenAndOneIsDeletedWithWhatWaitedForIt() {
        SsfStreamConfiguration acme = pollStream("acme");
        SsfStreamConfiguration globex = pushStream("globex");
        assertThat(this.administration.getEventStreams()).extracting(SsfEventStream::receiver)
            .containsExactlyInAnyOrder("acme", "globex");
        assertThat(this.administration.findEventStream(globex.streamId()).orElseThrow().isPush()).isTrue();

        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.administration.deleteStream(acme.streamId());
        assertThat(this.administration.getEventStreams()).extracting(SsfEventStream::receiver)
            .containsExactly("globex");
        assertThat(this.transmitter.streamReaderService().getStreams("acme")).isEmpty();
        // the receiver may come back with a new stream, which starts empty
        assertThat(poll("acme", pollStream("acme"))).isEmpty();
    }

    @Test
    void verificationIsSentWithoutBeingAskedFor() throws Exception {
        SsfStreamConfiguration stream = pushStream("acme");
        this.administration.sendVerification(stream.streamId());
        assertThat(this.pusher.pushes).hasSize(1);
        JWTClaimsSet verification = claims(this.pusher.pushes.get(0).encodedSet());
        assertThat(event(verification, SsfEventTypes.SSF_STREAM_VERIFICATION)).doesNotContainKey("state");
    }

    @Test
    void receiverMayChangeAStatusTheTransmitterSet() {
        // SSF 1.0, section 8.1.2.2 lets the receiver update the status and does not
        // tell apart who set it before
        SsfStreamConfiguration stream = pushStream("acme");
        this.administration.updateStatus(stream.streamId(), SsfStreamStatus.DISABLED, "maintenance");
        assertThat(this.transmitter.streamManagementService()
            .updateStatus("acme", stream.streamId(), SsfStreamStatus.ENABLED, null)
            .status()).isEqualTo(SsfStreamStatus.ENABLED);
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        // the event that told of the status, and the one since
        assertThat(this.pusher.pushes).hasSize(2);
    }

    @Test
    void pausedStreamStillLearnsOfItWhenItsReceiverChangedTheStreamBeforeItFetched() throws Exception {
        SsfStreamConfiguration stream = pollStream("acme");
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.administration.updateStatus(stream.streamId(), SsfStreamStatus.PAUSED, "maintenance");
        // every change of the stream holds what waits again; not the event about the
        // status (SSF 1.0, section 8.1.5)
        this.transmitter.streamManagementService()
            .updateStream("acme", stream.streamId(), SsfStreamRequest.poll(List.of("CaepSessionRevoked"), "changed"));

        Map<String, String> sets = poll("acme", stream);
        assertThat(sets).hasSize(1);
        assertThat(event(claims(sets.values().iterator().next()), SsfEventTypes.SSF_STREAM_UPDATED))
            .containsEntry("status", "paused");
    }

    @Test
    void disabledStreamStillLearnsOfItWhenItsReceiverChangedTheStreamBeforeItFetched() throws Exception {
        SsfStreamConfiguration stream = pollStream("acme");
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.administration.updateStatus(stream.streamId(), SsfStreamStatus.DISABLED, "contract ended");
        this.transmitter.streamManagementService()
            .updateStream("acme", stream.streamId(), SsfStreamRequest.poll(List.of("CaepSessionRevoked"), "changed"));

        Map<String, String> sets = poll("acme", stream);
        assertThat(sets).hasSize(1);
        assertThat(event(claims(sets.values().iterator().next()), SsfEventTypes.SSF_STREAM_UPDATED))
            .containsEntry("status", "disabled");
    }

}
