package org.easyssf.transmitter;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfEventMapper;
import org.easyssf.transmitter.stream.SsfEventMappingContext;
import org.easyssf.transmitter.stream.SsfSubjectMapper;
import org.easyssf.transmitter.stream.SsfTransmitterException;
import org.easyssf.transmitter.stream.SsfTransmitterException.Reason;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Receivers that know the subjects of a transmitter by identifiers of their own: here
 * pairwise ones, a different identifier of a user for every receiver.
 */
class SsfSubjectMapperTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.issSub(ISSUER, "user-1"));

    /**
     * Gives every receiver an identifier of its own for a user, and finds the user again
     * for an identifier a receiver names; a receiver called "stranger" knows no user.
     */
    private static final SsfSubjectMapper PAIRWISE = new SsfSubjectMapper() {
        @Override
        public Map<String, Object> toReceiver(SsfEventMappingContext context, SsfSubject subject) {
            if (context.receiver().equals("stranger")) {
                return null;
            }
            // as an identity provider does: by the client the receiver is, if it is one
            return SsfSubjectIdentifiers.issSub(ISSUER,
                    context.clientId().orElse(context.receiver()) + "~" + subject.subject());
        }

        @Override
        public Map<String, Object> fromReceiver(SsfEventMappingContext context, Map<String, Object> subject) {
            String prefix = context.clientId().orElse(context.receiver()) + "~";
            String named = String.valueOf(subject.get("sub"));
            return named.startsWith(prefix) ? SsfSubjectIdentifiers.issSub(ISSUER, named.substring(prefix.length()))
                    : null;
        }
    };

    private static final SsfSubject ADMIN = SsfSubject.from(SsfSubjectIdentifiers.issSub(ISSUER, "admin-1"));

    /**
     * Names the "actor" of an event as the receiver knows it, with the subject mapper of
     * the transmitter, and keeps events with a "secret" member from the receiver called
     * "globex".
     */
    private static final SsfEventMapper ACTOR = (context, payload) -> {
        if (payload.containsKey("secret") && context.receiver().equals("globex")) {
            return null;
        }
        if (!(payload.get("actor") instanceof Map<?, ?>)) {
            return payload;
        }
        Map<String, Object> mapped = new LinkedHashMap<>(payload);
        @SuppressWarnings("unchecked")
        Map<String, Object> actor = (Map<String, Object>) payload.get("actor");
        mapped.put("actor", context.toReceiver(actor));
        return mapped;
    };

    private final InMemorySsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    private SsfTransmitter transmitter;

    private SsfTransmitter transmitter(SsfTransmitterSettings.Builder settings) {
        this.transmitter = SsfTransmitter.builder(settings.build(), NimbusSsfSetSigner.generate())
            .subjectMapper(PAIRWISE)
            .eventMapper(ACTOR)
            .receiverRegistrationStore(this.registrations)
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

    private SsfStreamConfiguration pushStream(String receiver) {
        return this.transmitter.streamManagementService()
            .createStream(receiver, SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
    }

    private static List<Object> subjectsOf(List<RecordingSetPusher.Push> pushes) throws Exception {
        List<Object> subjects = new java.util.ArrayList<>();
        for (RecordingSetPusher.Push push : pushes) {
            subjects.add(SignedJWT.parse(push.encodedSet()).getJWTClaimsSet().getJSONObjectClaim("sub_id").get("sub"));
        }
        return subjects;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> eventOf(RecordingSetPusher.Push push) throws Exception {
        Map<String, Object> events = SignedJWT.parse(push.encodedSet()).getJWTClaimsSet().getJSONObjectClaim("events");
        return (Map<String, Object>) events.values().iterator().next();
    }

    private static List<Object> actorsOf(List<RecordingSetPusher.Push> pushes) throws Exception {
        List<Object> actors = new java.util.ArrayList<>();
        for (RecordingSetPusher.Push push : pushes) {
            actors.add(((Map<?, ?>) eventOf(push).get("actor")).get("sub"));
        }
        return actors;
    }

    @Test
    void receiverThatIsNotToHearOfASubjectGetsNoSet() {
        transmitter(SsfTransmitterSettings.builder(ISSUER));
        pushStream("stranger");
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).isEmpty();
        assertThat(this.pusher.pushes).isEmpty();
    }

    @Test
    void receiverTheEventMapperLeavesOutGetsNoSet() throws Exception {
        transmitter(SsfTransmitterSettings.builder(ISSUER));
        pushStream("acme");
        pushStream("globex");
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", Map.of("secret", "x")), USER))
            .hasSize(1);
        assertThat(subjectsOf(this.pusher.pushes)).containsExactly("acme~user-1");
    }

    @Test
    void subjectInThePayloadIsTheOneTheReceiverKnows() throws Exception {
        transmitter(SsfTransmitterSettings.builder(ISSUER));
        pushStream("acme");
        pushStream("globex");
        Map<String, Object> payload = Map.of("actor", ADMIN.raw(), "reason", "policy");
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", payload), USER)).hasSize(2);
        assertThat(subjectsOf(this.pusher.pushes)).containsExactlyInAnyOrder("acme~user-1", "globex~user-1");
        // the same mapping as for sub_id, and nothing else of the payload changed
        assertThat(actorsOf(this.pusher.pushes)).containsExactlyInAnyOrder("acme~admin-1", "globex~admin-1");
        assertThat(eventOf(this.pusher.pushes.get(0))).containsEntry("reason", "policy");
        // what the application published is as it was
        assertThat(payload.get("actor")).isEqualTo(ADMIN.raw());
    }

    @Test
    void eventWithoutPayloadReachesTheEventMapperAsAnEmptyOne() throws Exception {
        transmitter(SsfTransmitterSettings.builder(ISSUER));
        pushStream("acme");
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        assertThat(eventOf(this.pusher.pushes.get(0))).isEmpty();
    }

    @Test
    void receiverThatIsAClientGetsTheIdentifierOfItsClient() throws Exception {
        // an identity provider with pairwise identifiers: the receiver is one of its
        // clients and finds in a SET the sub of its ID tokens
        this.registrations.save(ISSUER, SsfReceiverRegistration.builder("acme").clientId("acme-client").build());
        transmitter(
                SsfTransmitterSettings.builder(ISSUER).defaultSubjects(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE));
        SsfStreamConfiguration acme = pushStream("acme");
        this.transmitter.streamManagementService()
            .addSubject("acme", acme.streamId(), SsfSubjectIdentifiers.issSub(ISSUER, "acme-client~user-1"));
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", Map.of("actor", ADMIN.raw())), USER))
            .hasSize(1);
        assertThat(subjectsOf(this.pusher.pushes)).containsExactly("acme-client~user-1");
        assertThat(actorsOf(this.pusher.pushes)).containsExactly("acme-client~admin-1");
    }

    @Test
    void everyReceiverGetsTheSubjectAsItKnowsIt() throws Exception {
        transmitter(SsfTransmitterSettings.builder(ISSUER));
        pushStream("acme");
        pushStream("globex");
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(2);
        // two receivers, two identifiers for the one user, and never the application's
        // own
        assertThat(subjectsOf(this.pusher.pushes)).containsExactlyInAnyOrder("acme~user-1", "globex~user-1");
    }

    @Test
    void subjectAReceiverNamesIsTheOneTheApplicationPublishes() throws Exception {
        // streams get the events of the subjects their receiver added, and of no other
        transmitter(
                SsfTransmitterSettings.builder(ISSUER).defaultSubjects(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE));
        SsfStreamConfiguration acme = pushStream("acme");
        pushStream("globex");

        // an identifier of another receiver, or a made up one, is none of its subjects
        assertThatExceptionOfType(SsfTransmitterException.class)
            .isThrownBy(() -> this.transmitter.streamManagementService()
                .addSubject("acme", acme.streamId(), SsfSubjectIdentifiers.issSub(ISSUER, "globex~user-1")))
            .satisfies((ex) -> assertThat(ex.getReason()).isEqualTo(Reason.NOT_FOUND));
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).isEmpty();

        // acme adds the user by the identifier it has for it
        this.transmitter.streamManagementService()
            .addSubject("acme", acme.streamId(), SsfSubjectIdentifiers.issSub(ISSUER, "acme~user-1"));
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        assertThat(subjectsOf(this.pusher.pushes)).containsExactly("acme~user-1");

        this.transmitter.streamManagementService()
            .removeSubject("acme", acme.streamId(), SsfSubjectIdentifiers.issSub(ISSUER, "acme~user-1"));
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).isEmpty();
    }

    @Test
    void eventsAboutAStreamItselfKeepTheStreamAsTheirSubject() throws Exception {
        transmitter(SsfTransmitterSettings.builder(ISSUER));
        SsfStreamConfiguration stream = pushStream("acme");
        this.transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "state");
        assertThat(
                SignedJWT.parse(this.pusher.pushes.get(0).encodedSet()).getJWTClaimsSet().getJSONObjectClaim("sub_id"))
            .containsEntry("format", "opaque")
            .containsEntry("id", stream.streamId());
    }

    @Test
    void eventMappersAreAskedOneAfterAnotherUntilOneKeepsTheEventBack() {
        SsfEventMapper first = (context, payload) -> payload.containsKey("drop") ? null : Map.of("first", true);
        java.util.List<Map<String, Object>> seen = new java.util.ArrayList<>();
        SsfEventMapper second = (context, payload) -> {
            seen.add(payload);
            Map<String, Object> mapped = new LinkedHashMap<>(payload);
            mapped.put("second", true);
            return mapped;
        };
        SsfEventMapper both = first.andThen(second);
        // the second gets what the first made of the payload
        assertThat(both.toReceiver(null, Map.of("x", 1))).containsOnlyKeys("first", "second");
        assertThat(seen).containsExactly(Map.of("first", true));
        // and is not asked for an event the first keeps from the receiver
        assertThat(both.toReceiver(null, Map.of("drop", true))).isNull();
        assertThat(seen).hasSize(1);
        assertThatIllegalArgumentException().isThrownBy(() -> first.andThen(null));
    }

}
