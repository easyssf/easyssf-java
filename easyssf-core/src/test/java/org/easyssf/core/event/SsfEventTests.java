package org.easyssf.core.event;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.risc.SsfRiscEvent;
import org.easyssf.core.stream.SsfStreamEvent;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SsfEventTests {

    private static final String CUSTOM = "https://events.acme.example/door-opened";

    @Test
    void initiatingEntityThatCaepDoesNotKnowIsNoneButStaysReadable() {
        SsfCaepEvent event = SsfCaepEvent.of("CaepSessionRevoked", Map.of("initiating_entity", "robot"));
        assertThat(event.initiator()).isNull();
        assertThat(event.initiatingEntity()).isEqualTo("robot");
        assertThat(SsfCaepEvent.of("CaepSessionRevoked", Map.of("initiating_entity", 1)).initiator()).isNull();
        assertThat(SsfCaepEvent.of("CaepSessionRevoked", Map.of()).initiator()).isNull();
        assertThat(SsfInitiatingEntity.from(null)).isNull();
        assertThat(SsfInitiatingEntity.from("ADMIN")).isNull();
    }

    @Test
    void streamEventIsOneOfTheTwoAboutAStream() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new SsfStreamEvent(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfStreamEvent.updated(null, "why"));
    }

    @Test
    void everyFamilyIsAnEventWithTypeAliasAndPayload() {
        List<SsfEvent> events = List.of(SsfCaepEvent.of("CaepSessionRevoked", Map.of("initiating_entity", "admin")),
                SsfRiscEvent.of("RiscAccountDisabled", Map.of("reason", "hijacking", "initiating_entity", "policy")),
                SsfStreamEvent.verification("state-1"), SsfGenericEvent.of(CUSTOM, Map.of("door", "front")));
        assertThat(events).extracting(SsfEvent::eventType)
            .containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED, SsfEventTypes.RISC_ACCOUNT_DISABLED,
                    SsfEventTypes.SSF_STREAM_VERIFICATION, CUSTOM);
        // a type nobody registered has no alias
        assertThat(events).extracting(SsfEvent::alias)
            .containsExactly("CaepSessionRevoked", "RiscAccountDisabled", "SsfStreamVerification", null);
        assertThat(events).extracting(SsfEvent::initiator)
            .containsExactly(SsfInitiatingEntity.ADMIN, SsfInitiatingEntity.POLICY, null, null);
        assertThat(events.get(3).payload()).containsEntry("door", "front");
        assertThat(SsfInitiatingEntity.SYSTEM.value()).isEqualTo("system");
    }

    @Test
    void streamEventsHaveWhatTheSpecificationGivesThem() {
        SsfStreamEvent verification = SsfStreamEvent.verification("state-1");
        assertThat(verification.isVerification()).isTrue();
        assertThat(verification.state()).isEqualTo("state-1");
        assertThat(verification.payload()).containsExactly(Map.entry("state", "state-1"));
        // a verification nobody asked for has no state
        assertThat(SsfStreamEvent.verification(null).payload()).isEmpty();

        SsfStreamEvent updated = SsfStreamEvent.updated("paused", "maintenance");
        assertThat(updated.isUpdated()).isTrue();
        assertThat(updated.eventType()).isEqualTo(SsfEventTypes.SSF_STREAM_UPDATED);
        assertThat(updated.status()).isEqualTo("paused");
        assertThat(updated.reason()).isEqualTo("maintenance");
        assertThat(SsfStreamEvent.updated("enabled", null).payload()).containsOnlyKeys("status");
    }

    @Test
    void eventsOfASetAreReadByFamilyOrAllOfThem() {
        Map<String, Object> events = new LinkedHashMap<>();
        events.put(SsfEventTypes.SSF_STREAM_VERIFICATION, Map.of("state", "state-1"));
        events.put(CUSTOM, Map.of("door", "front"));
        events.put(SsfEventTypes.CAEP_SESSION_REVOKED, "not an object");
        SsfEventToken token = new SsfEventToken("jti-1", "https://transmitter.example", Instant.now(), List.of(),
                events, null, null, Map.of());

        assertThat(SsfStreamEvent.in(token)).singleElement()
            .satisfies((event) -> assertThat(event.state()).isEqualTo("state-1"));
        List<SsfGenericEvent> all = SsfGenericEvent.in(token);
        assertThat(all).extracting(SsfGenericEvent::eventType)
            .containsExactly(SsfEventTypes.SSF_STREAM_VERIFICATION, CUSTOM, SsfEventTypes.CAEP_SESSION_REVOKED);
        // members that are no object are no members
        assertThat(all.get(2).payload()).isEmpty();
        assertThat(SsfGenericEvent.of("CaepSessionRevoked", null).eventType())
            .isEqualTo(SsfEventTypes.CAEP_SESSION_REVOKED);
    }

}
