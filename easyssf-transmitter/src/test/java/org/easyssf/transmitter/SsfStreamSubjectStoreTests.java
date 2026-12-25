package org.easyssf.transmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.InMemorySsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which stream gets the events of which subject when streams get those of the subjects
 * that were added to them only ({@code default_subjects} {@code NONE}).
 */
class SsfStreamSubjectStoreTests {

    private static final String ACME = "https://ssf.example/tenants/acme";

    private static final String GLOBEX = "https://ssf.example/tenants/globex";

    private static final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private static final Map<String, Object> USER = SsfSubjectIdentifiers.email("user@example.com");

    private static final Map<String, Object> TENANT = SsfSubjectIdentifiers.opaque("tenant-1");

    private static final Map<String, Object> SESSION = SsfSubjectIdentifiers.opaque("session-1");

    /** shared by the transmitters, as a store in a database would be */
    private final InMemorySsfStreamSubjectStore subjectStore = new InMemorySsfStreamSubjectStore();

    private final SsfTransmitter acme = transmitter(ACME);

    private final SsfTransmitter globex = transmitter(GLOBEX);

    private SsfTransmitter transmitter(String issuer) {
        SsfTransmitterSettings settings = SsfTransmitterSettings.builder(issuer)
            .defaultSubjects(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE)
            .build();
        return SsfTransmitter.builder(settings, signer).subjectStore(this.subjectStore).build();
    }

    @AfterEach
    void close() {
        this.acme.close();
        this.globex.close();
    }

    private static SsfStreamConfiguration createStream(SsfTransmitter transmitter, String receiver) {
        return transmitter.streamManagementService()
            .createStream(receiver, SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
    }

    private static int published(SsfTransmitter transmitter, Map<String, Object> subject) {
        return transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), SsfSubject.from(subject)).size();
    }

    private static Map<String, Object> complex(Map<String, Map<String, Object>> members) {
        return SsfSubjectIdentifiers.complex(members);
    }

    @Test
    void streamWithoutSubjectsGetsNothing() {
        createStream(this.acme, "receiver");
        assertThat(published(this.acme, USER)).isZero();
    }

    @Test
    void subjectOfOneStreamIsNotThatOfAnother() {
        SsfStreamConfiguration first = createStream(this.acme, "first");
        createStream(this.acme, "second");
        this.acme.streamManagementService().addSubject("first", first.streamId(), USER);
        assertThat(published(this.acme, USER)).isEqualTo(1);
        assertThat(published(this.acme, SsfSubjectIdentifiers.email("other@example.com"))).isZero();
    }

    @Test
    void subjectOfOneTenantIsNotThatOfAnother() {
        SsfStreamConfiguration stream = createStream(this.acme, "receiver");
        createStream(this.globex, "receiver");
        this.acme.streamManagementService().addSubject("receiver", stream.streamId(), USER);
        assertThat(published(this.globex, USER)).isZero();
        assertThat(published(this.acme, USER)).isEqualTo(1);
    }

    @Test
    void complexSubjectOfAStreamNeedsAllItsMembersInTheEvent() {
        SsfStreamConfiguration stream = createStream(this.acme, "receiver");
        this.acme.streamManagementService()
            .addSubject("receiver", stream.streamId(), complex(Map.of("user", USER, "tenant", TENANT)));

        assertThat(published(this.acme, USER)).isZero();
        assertThat(published(this.acme, complex(Map.of("user", USER)))).isZero();
        assertThat(published(this.acme, complex(Map.of("user", USER, "tenant", SsfSubjectIdentifiers.opaque("x")))))
            .isZero();
        assertThat(published(this.acme, complex(Map.of("user", USER, "tenant", TENANT)))).isEqualTo(1);
        // what the stream's subject leaves out matches anything
        assertThat(published(this.acme, complex(Map.of("user", USER, "tenant", TENANT, "session", SESSION))))
            .isEqualTo(1);
    }

    @Test
    void simpleSubjectOfAStreamMatchesAMemberOfTheEventsSubject() {
        SsfStreamConfiguration stream = createStream(this.acme, "receiver");
        this.acme.streamManagementService().addSubject("receiver", stream.streamId(), USER);
        assertThat(published(this.acme, complex(Map.of("user", USER, "session", SESSION)))).isEqualTo(1);
        assertThat(published(this.acme, complex(Map.of("session", SESSION)))).isZero();
    }

    @Test
    void subjectIsTheSameInWhateverOrderItsMembersCome() {
        SsfStreamConfiguration stream = createStream(this.acme, "receiver");
        Map<String, Object> added = new LinkedHashMap<>();
        added.put("email", "user@example.com");
        added.put("format", "email");
        this.acme.streamManagementService().addSubject("receiver", stream.streamId(), added);
        this.acme.streamManagementService().addSubject("receiver", stream.streamId(), USER);
        assertThat(published(this.acme, USER)).isEqualTo(1);

        this.acme.streamManagementService().removeSubject("receiver", stream.streamId(), USER);
        assertThat(published(this.acme, USER)).isZero();
    }

    @Test
    void registrationsOfADeletedStreamAreGone() {
        SsfStreamConfiguration stream = createStream(this.acme, "receiver");
        this.acme.streamManagementService().addSubject("receiver", stream.streamId(), USER);
        assertThat(this.subjectStore.findStreams(ACME, List.of(USER), SsfStreamSubjectStore.Kind.FOLLOWED))
            .containsExactly(stream.streamId());

        this.acme.streamManagementService().deleteStream("receiver", stream.streamId());
        assertThat(this.subjectStore.findStreams(ACME, List.of(USER), SsfStreamSubjectStore.Kind.FOLLOWED)).isEmpty();
        createStream(this.acme, "receiver");
        assertThat(published(this.acme, USER)).isZero();
    }

}
