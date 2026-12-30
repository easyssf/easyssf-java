package org.easyssf.receiver.event;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfGenericEvent;
import org.easyssf.core.risc.SsfRiscEvent;
import org.easyssf.core.scim.SsfScimEvent;
import org.easyssf.core.stream.SsfStreamEvent;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.easyssf.core.event.SsfSubjectIdentifiers.opaque;

class SsfEventContextTests {

    private static final Instant ISSUED_AT = Instant.parse("2026-10-02T10:00:00Z");

    @Test
    void findsEventsByAliasAndUri() {
        SsfEventContext context = context(Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of("reason", "admin")), null);
        assertThat(context.hasEvent("CaepSessionRevoked")).isTrue();
        assertThat(context.hasEvent(SsfEventTypes.CAEP_SESSION_REVOKED)).isTrue();
        assertThat(context.hasEvent("CaepCredentialChange")).isFalse();
        assertThat(context.eventFor("CaepSessionRevoked")).containsEntry("reason", "admin");
        assertThat(context.eventFor("CaepCredentialChange")).isNull();
        assertThat(context.eventTypes()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED);
    }

    @Test
    void eventsAreOfTheTypeOfTheirFamily() {
        String vendorType = "https://schemas.example.org/event-type/widget-replaced";
        Map<String, Object> events = new java.util.LinkedHashMap<>();
        events.put(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of("initiating_entity", "admin"));
        events.put(SsfEventTypes.RISC_ACCOUNT_DISABLED, Map.of("reason", "hijacking"));
        events.put(SsfEventTypes.SSF_STREAM_VERIFICATION, Map.of("state", "abc"));
        events.put(vendorType, Map.of("widget", "w-1"));
        SsfEventContext context = context(events, null);

        assertThat(context.events()).extracting(SsfEvent::eventType)
            .containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED, SsfEventTypes.RISC_ACCOUNT_DISABLED,
                    SsfEventTypes.SSF_STREAM_VERIFICATION, vendorType);
        assertThat(context.events().get(0)).isInstanceOf(SsfCaepEvent.class);
        assertThat(context.events().get(1)).isInstanceOf(SsfRiscEvent.class);
        assertThat(context.events().get(2)).isInstanceOf(SsfStreamEvent.class);
        // an event type without a model is still an event
        assertThat(context.events().get(3)).isInstanceOf(SsfGenericEvent.class);
        assertThat(context.events().get(3).payload()).containsEntry("widget", "w-1");

        assertThat(context.events(SsfCaepEvent.class)).singleElement()
            .satisfies((event) -> assertThat(event.initiatingEntity()).isEqualTo("admin"));
        assertThat(context.events(SsfStreamEvent.class)).singleElement()
            .satisfies((event) -> assertThat(event.state()).isEqualTo("abc"));
        assertThat(context.events(SsfGenericEvent.class)).hasSize(1);
        assertThat(context.events(SsfEvent.class)).hasSize(4);
        assertThat(context(Map.of(vendorType, Map.of()), null).events(SsfCaepEvent.class)).isEmpty();
    }

    @Test
    void typedHandlerIsCalledForEveryEventOfItsTypeAndForNoOther() {
        Map<String, Object> events = new java.util.LinkedHashMap<>();
        events.put(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of());
        events.put(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, Map.of());
        events.put(SsfEventTypes.RISC_ACCOUNT_DISABLED, Map.of());
        List<String> handled = new java.util.ArrayList<>();
        SsfEventHandler caep = SsfEventHandler.forEvents(SsfCaepEvent.class,
                (event, eventContext) -> handled.add(event.alias() + " of " + eventContext.idempotencyKey()));

        caep.handle(context(events, null));
        assertThat(handled).containsExactly("CaepSessionRevoked of https://idp.example::jti-1",
                "CaepCredentialChange of https://idp.example::jti-1");

        handled.clear();
        caep.handle(context(Map.of(SsfEventTypes.RISC_ACCOUNT_DISABLED, Map.of()), null));
        assertThat(handled).isEmpty();
    }

    /**
     * A handler for a class of the application is never called, as the receiver makes the
     * events and makes none of that class: said when the handler is made.
     */
    @Test
    void handlerForATypeTheReceiverMakesNoEventsOfIsRefused() {
        record OwnEvent(
                String eventType,
                Map<String, Object> payload
        ) implements SsfEvent {
        }
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventHandler.forEvents(OwnEvent.class, (event, eventContext) -> {
            }))
            .withMessageContaining("OwnEvent")
            .withMessageContaining("SsfGenericEvent");
        // every type the receiver makes, and what all of them are
        for (Class<? extends SsfEvent> type : List.of(SsfCaepEvent.class, SsfRiscEvent.class, SsfScimEvent.class,
                SsfStreamEvent.class, SsfGenericEvent.class, SsfEvent.class)) {
            assertThat(SsfEventHandler.forEvents(type, (event, eventContext) -> {
            })).as(type.getSimpleName()).isNotNull();
        }
    }

    @Test
    void vendorEventTypesAreAddressedByUri() {
        String vendorType = "https://schemas.example.org/event-type/widget-replaced";
        SsfEventContext context = context(Map.of(vendorType, Map.of()), null);
        assertThat(context.hasEvent(vendorType)).isTrue();
        assertThat(SsfEventTypes.aliasOf(vendorType)).isEqualTo(vendorType);
    }

    @Test
    void idempotencyKeyIsIssuerAndJti() {
        SsfEventContext context = context(Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of()), null);
        assertThat(context.idempotencyKey()).isEqualTo("https://idp.example::jti-1");
        assertThat(context.idempotencyKey()).isEqualTo(context.eventToken().idempotencyKey());
    }

    @Test
    void subjectIsTakenFromSubId() {
        SsfEventContext context = context(Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of()), opaque("abc"));
        assertThat(context.subjectFor("CaepSessionRevoked").opaqueId()).isEqualTo("abc");
    }

    @Test
    void subjectFallsBackToEventSubjectOfEarlyDrafts() {
        Map<String, Object> event = Map.of("subject", Map.of("session", opaque("session-1")));
        SsfEventContext context = context(Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, event), null);
        assertThat(context.subject().isEmpty()).isTrue();
        assertThat(context.subjectFor("CaepSessionRevoked").sessionId()).isEqualTo("session-1");
    }

    @Test
    void eventTimestampInSecondsOrMillisecondsElseIssuedAt() {
        Instant occurred = Instant.parse("2026-10-02T09:59:00Z");
        assertThat(timestamp(Map.of("event_timestamp", occurred.getEpochSecond()))).isEqualTo(occurred);
        assertThat(timestamp(Map.of("event_timestamp", occurred.toEpochMilli()))).isEqualTo(occurred);
        assertThat(timestamp(Map.of())).isEqualTo(ISSUED_AT);
    }

    @Test
    void transmitterIsResponsibleForItsOwnIssuerAndThoseItWasGiven() {
        SsfEventToken token = new SsfEventToken("jti-1", "https://idp.example", ISSUED_AT, List.of(), Map.of(), null,
                null, Map.of());
        assertThat(new SsfEventContext(token).subjectIssuers()).containsExactly("https://idp.example");
        assertThat(new SsfEventContext(token, null).subjectIssuers()).containsExactly("https://idp.example");
        assertThat(new SsfEventContext(token, List.of("https://tokens.example", " ", "https://idp.example"))
            .subjectIssuers()).containsExactly("https://idp.example", "https://tokens.example");
    }

    private static Instant timestamp(Map<String, Object> event) {
        return context(Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, event), null).eventTimestamp("CaepSessionRevoked");
    }

    private static SsfEventContext context(Map<String, Object> events, Map<String, Object> subjectId) {
        return new SsfEventContext(new SsfEventToken("jti-1", "https://idp.example", ISSUED_AT, List.of(), events,
                subjectId, null, Map.of()));
    }

}
