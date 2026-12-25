package org.easyssf.transmitter;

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
 * Where a stream gets the events of every subject ({@code default_subjects} {@code ALL},
 * SSF 1.0, section 7.1): a receiver removes the subjects it does not want, and may add
 * them again.
 */
class SsfSubjectExclusionTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final Map<String, Object> USER = SsfSubjectIdentifiers.email("user@example.com");

    private static final Map<String, Object> OTHER = SsfSubjectIdentifiers.email("other@example.com");

    private static final Map<String, Object> SESSION = SsfSubjectIdentifiers.opaque("session-1");

    private final InMemorySsfStreamSubjectStore subjectStore = new InMemorySsfStreamSubjectStore();

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
        .subjectStore(this.subjectStore)
        .build();

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    private SsfStreamConfiguration createStream(String receiver) {
        return this.transmitter.streamManagementService()
            .createStream(receiver, SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
    }

    private int published(Map<String, Object> subject) {
        return this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), SsfSubject.from(subject)).size();
    }

    @Test
    void removedSubjectIsNotDeliveredAnyMore() {
        SsfStreamConfiguration stream = createStream("receiver");
        assertThat(published(USER)).isEqualTo(1);

        this.transmitter.streamManagementService().removeSubject("receiver", stream.streamId(), USER);
        assertThat(published(USER)).isZero();
        assertThat(published(OTHER)).isEqualTo(1);
    }

    @Test
    void removedSubjectIsNotDeliveredAsAMemberOfAnotherEither() {
        SsfStreamConfiguration stream = createStream("receiver");
        this.transmitter.streamManagementService().removeSubject("receiver", stream.streamId(), USER);
        assertThat(published(SsfSubjectIdentifiers.complex(USER, SESSION))).isZero();
        assertThat(published(SsfSubjectIdentifiers.complex(OTHER, SESSION))).isEqualTo(1);
    }

    @Test
    void removalOfOneStreamDoesNotCountForAnother() {
        SsfStreamConfiguration first = createStream("first");
        createStream("second");
        this.transmitter.streamManagementService().removeSubject("first", first.streamId(), USER);
        assertThat(published(USER)).isEqualTo(1);
        assertThat(this.subjectStore.findStreams(ISSUER, List.of(USER), SsfStreamSubjectStore.Kind.EXCLUDED))
            .containsExactly(first.streamId());
    }

    @Test
    void subjectThatIsAddedAgainIsDeliveredAgain() {
        SsfStreamConfiguration stream = createStream("receiver");
        this.transmitter.streamManagementService().removeSubject("receiver", stream.streamId(), USER);
        this.transmitter.streamManagementService().removeSubject("receiver", stream.streamId(), USER);
        assertThat(published(USER)).isZero();

        this.transmitter.streamManagementService().addSubject("receiver", stream.streamId(), USER);
        assertThat(published(USER)).isEqualTo(1);
        // nothing is kept for a subject the stream gets anyway
        for (SsfStreamSubjectStore.Kind kind : SsfStreamSubjectStore.Kind.values()) {
            assertThat(this.subjectStore.findStreams(ISSUER, List.of(USER), kind)).isEmpty();
        }
    }

    @Test
    void addingASubjectTheStreamGetsAnywayChangesNothing() {
        SsfStreamConfiguration stream = createStream("receiver");
        this.transmitter.streamManagementService().addSubject("receiver", stream.streamId(), USER);
        assertThat(published(USER)).isEqualTo(1);
        assertThat(published(OTHER)).isEqualTo(1);
    }

    @Test
    void registrationOfASubjectIsOfOneKind() {
        this.subjectStore.register(ISSUER, "stream-1", USER, SsfStreamSubjectStore.Kind.FOLLOWED);
        this.subjectStore.register(ISSUER, "stream-1", USER, SsfStreamSubjectStore.Kind.EXCLUDED);
        assertThat(this.subjectStore.findStreams(ISSUER, List.of(USER), SsfStreamSubjectStore.Kind.FOLLOWED)).isEmpty();
        assertThat(this.subjectStore.findStreams(ISSUER, List.of(USER), SsfStreamSubjectStore.Kind.EXCLUDED))
            .containsExactly("stream-1");

        assertThat(this.subjectStore.unregister(ISSUER, "stream-1", USER)).isTrue();
        assertThat(this.subjectStore.unregister(ISSUER, "stream-1", USER)).isFalse();
        assertThat(this.subjectStore.findStreams(ISSUER, List.of(USER), SsfStreamSubjectStore.Kind.EXCLUDED)).isEmpty();
    }

}
