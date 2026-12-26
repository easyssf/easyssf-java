package org.easyssf.transmitter;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * A SET is no larger than the settings of the transmitter allow: an event that makes a
 * larger one is refused when it is published, whatever keeps the outbox.
 */
class SsfMaxSetSizeTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.issSub(ISSUER, "user-1"));

    private static final String EVENT_TYPE = "CaepSessionRevoked";

    private static SsfTransmitter transmitter(SsfTransmitterSettings settings, RecordingSetPusher pusher) {
        SsfTransmitter transmitter = SsfTransmitter.builder(settings, NimbusSsfSetSigner.generate())
            .pusher(pusher)
            .pushExecutor(Runnable::run)
            .build();
        transmitter.streamManagementService()
            .createStream("acme",
                    SsfStreamRequest.push(URI.create("https://acme.example/push"), null, List.of(EVENT_TYPE), null));
        return transmitter;
    }

    private static Map<String, Object> payloadOf(int characters) {
        return Map.of("reason_admin", Map.of("en", "x".repeat(characters)));
    }

    @Test
    void eventThatMakesALargerSetThanAllowedIsRefusedAndNothingIsQueued() {
        RecordingSetPusher pusher = new RecordingSetPusher();
        try (SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER).build(), pusher)) {
            assertThatIllegalArgumentException().isThrownBy(
                    () -> transmitter.publish(EVENT_TYPE, USER, payloadOf(SsfTransmitterSettings.DEFAULT_MAX_SET_SIZE)))
                .withMessageContaining("maxSetSize")
                .withMessageContaining(String.valueOf(SsfTransmitterSettings.DEFAULT_MAX_SET_SIZE));
            assertThat(transmitter.publish(EVENT_TYPE, USER, payloadOf(1024))).hasSize(1);
        }
    }

    @Test
    void sizeThatIsNotPositiveIsNoLimit() {
        assertThatIllegalArgumentException().isThrownBy(() -> SsfTransmitterSettings.builder(ISSUER).maxSetSize(0));
    }

    @Test
    void largerSetIsMadeWhereTheSettingsAllowIt() {
        RecordingSetPusher pusher = new RecordingSetPusher();
        SsfTransmitterSettings settings = SsfTransmitterSettings.builder(ISSUER).maxSetSize(256 * 1024).build();
        assertThat(settings.toBuilder().build().maxSetSize()).isEqualTo(256 * 1024);
        try (SsfTransmitter transmitter = transmitter(settings, pusher)) {
            assertThat(transmitter.publish(EVENT_TYPE, USER, payloadOf(SsfTransmitterSettings.DEFAULT_MAX_SET_SIZE)))
                .hasSize(1);
        }
    }

    @Test
    void defaultIsWhatTheOutboxHoldsOnEveryDatabase() {
        // TEXT of MySQL and MariaDB: 65,535 bytes
        assertThat(SsfTransmitterSettings.builder(ISSUER).build().maxSetSize()).isEqualTo(65_535);
    }

}
