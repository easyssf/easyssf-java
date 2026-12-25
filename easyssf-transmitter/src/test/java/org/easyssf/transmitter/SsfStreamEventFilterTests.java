package org.easyssf.transmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamEventFilter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the application says about which event is one for which stream.
 */
class SsfStreamEventFilterTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final SsfSubject ACME_USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@acme.example"));

    private static final SsfSubject GLOBEX_USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@globex.example"));

    private final InMemorySsfStreamStore streamStore = new InMemorySsfStreamStore();

    private SsfTransmitter transmitter(String defaultSubjects, SsfStreamEventFilter eventFilter) {
        return SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).defaultSubjects(defaultSubjects).build(),
                    NimbusSsfSetSigner.generate())
            .streamStore(this.streamStore)
            .eventFilter(eventFilter)
            .build();
    }

    private static SsfStreamConfiguration createStream(SsfTransmitter transmitter, String receiver) {
        return transmitter.streamManagementService()
            .createStream(receiver, SsfStreamRequest.poll(List.of("CaepSessionRevoked", "CaepCredentialChange"), null));
    }

    private static int published(SsfTransmitter transmitter, String eventType, SsfSubject subject) {
        return transmitter.publish(SsfCaepEvent.of(eventType, null), subject).size();
    }

    /** a receiver learns of the users of the customer it serves, noted at its stream */
    private static boolean ofTheCustomer(SsfEventStream stream, String eventType, SsfSubject subject) {
        String domain = stream.metadata().attribute("customer-domain");
        return domain != null && subject.email() != null && subject.email().endsWith("@" + domain);
    }

    private void note(SsfStreamConfiguration stream, String domain) {
        SsfEventStream stored = this.streamStore.find(ISSUER, stream.streamId()).orElseThrow();
        this.streamStore
            .save(stored.toBuilder().metadata(stored.metadata().withAttribute("customer-domain", domain)).build());
    }

    @Test
    void streamDoesNotGetWhatTheFilterRefusesAlthoughItGetsEverySubject() {
        try (SsfTransmitter transmitter = transmitter("ALL", SsfStreamEventFilterTests::ofTheCustomer)) {
            SsfStreamConfiguration acme = createStream(transmitter, "acme");
            createStream(transmitter, "unknown");
            note(acme, "acme.example");

            assertThat(published(transmitter, "CaepSessionRevoked", GLOBEX_USER)).isZero();
            assertThat(published(transmitter, "CaepSessionRevoked", ACME_USER)).isEqualTo(1);
        }
    }

    @Test
    void streamDoesNotGetWhatTheFilterRefusesAlthoughItsReceiverRegisteredTheSubject() {
        try (SsfTransmitter transmitter = transmitter("NONE", SsfStreamEventFilterTests::ofTheCustomer)) {
            SsfStreamConfiguration acme = createStream(transmitter, "acme");
            note(acme, "acme.example");
            transmitter.streamManagementService().addSubject("acme", acme.streamId(), GLOBEX_USER.raw());
            transmitter.streamManagementService().addSubject("acme", acme.streamId(), ACME_USER.raw());

            assertThat(published(transmitter, "CaepSessionRevoked", GLOBEX_USER)).isZero();
            assertThat(published(transmitter, "CaepSessionRevoked", ACME_USER)).isEqualTo(1);
        }
    }

    @Test
    void filterIsAskedOnlyForStreamsThatWouldGetTheEvent() {
        List<String> asked = new CopyOnWriteArrayList<>();
        SsfStreamEventFilter recording = (stream, eventType, subject) -> {
            asked.add(stream.receiver() + " " + eventType);
            return true;
        };
        try (SsfTransmitter transmitter = transmitter("ALL", recording)) {
            SsfStreamConfiguration first = createStream(transmitter, "first");
            SsfStreamConfiguration second = createStream(transmitter, "second");
            SsfStreamConfiguration third = transmitter.streamManagementService()
                .createStream("third", SsfStreamRequest.poll(List.of("CaepCredentialChange"), null));
            transmitter.streamManagementService().updateStatus("first", first.streamId(), "disabled", null);
            transmitter.streamManagementService().removeSubject("third", third.streamId(), ACME_USER.raw());

            assertThat(published(transmitter, "CaepSessionRevoked", ACME_USER)).isEqualTo(1);
            assertThat(asked).containsExactly("second " + SsfEventTypes.CAEP_SESSION_REVOKED);

            // a verification event is about the stream and not asked for
            asked.clear();
            transmitter.streamManagementService().requestVerification("second", second.streamId(), "state");
            assertThat(asked).isEmpty();
            Map<?, ?> sets = (Map<?, ?>) transmitter.pollService()
                .poll("second", second.streamId(), Map.of())
                .get("sets");
            assertThat(sets).hasSize(2);
        }
    }

    @Test
    void everyEventIsForEveryStreamUnlessTheApplicationSaysOtherwise() {
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .build()) {
            createStream(transmitter, "first");
            createStream(transmitter, "second");
            assertThat(published(transmitter, "CaepCredentialChange", GLOBEX_USER)).isEqualTo(2);
        }
    }

}
