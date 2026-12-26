package org.easyssf.core.stream;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * An event about a stream itself, which a transmitter sends without anything having
 * happened to a subject: the verification event (SSF 1.0, section 8.1.4.1) and the stream
 * updated event (section 8.1.5). Their subject is the stream.
 *
 * @param eventType the event type, {@link SsfEventTypes#SSF_STREAM_VERIFICATION} or
 * {@link SsfEventTypes#SSF_STREAM_UPDATED}
 * @param payload the members of the event
 */
public record SsfStreamEvent(
        String eventType,
        Map<String, Object> payload
) implements SsfEvent {

    public SsfStreamEvent {
        SsfAssert.isTrue(isStreamEvent(eventType), "eventType must be the verification or the stream updated event");
        payload = SsfCollections.copyOf(payload);
    }

    /**
     * A verification event (SSF 1.0, section 8.1.4.1).
     * @param state the {@code state} of the verification request the event answers,
     * {@code null} for an event nobody asked for
     */
    public static SsfStreamEvent verification(String state) {
        return new SsfStreamEvent(SsfEventTypes.SSF_STREAM_VERIFICATION,
                (state != null) ? Map.of("state", state) : Map.of());
    }

    /**
     * A stream updated event (SSF 1.0, section 8.1.5): the transmitter changed the status
     * of the stream.
     * @param status the status the stream has now: {@code enabled}, {@code paused} or
     * {@code disabled}
     * @param reason why, {@code null} for none
     */
    public static SsfStreamEvent updated(String status, String reason) {
        SsfAssert.hasText(status, "status must not be empty");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", status);
        if (reason != null) {
            payload.put("reason", reason);
        }
        return new SsfStreamEvent(SsfEventTypes.SSF_STREAM_UPDATED, payload);
    }

    /**
     * The events about the stream in a SET.
     * @param eventToken a verified SET
     * @return the stream events, empty if the SET carries none
     */
    @SuppressWarnings("unchecked")
    public static List<SsfStreamEvent> in(SsfEventToken eventToken) {
        SsfAssert.notNull(eventToken, "eventToken must not be null");
        List<SsfStreamEvent> events = new ArrayList<>();
        eventToken.events().forEach((eventType, payload) -> {
            if (isStreamEvent(eventType)) {
                events.add(new SsfStreamEvent(eventType,
                        (payload instanceof Map<?, ?> map) ? (Map<String, Object>) map : Map.of()));
            }
        });
        return List.copyOf(events);
    }

    /**
     * @return whether this is the verification event
     */
    public boolean isVerification() {
        return SsfEventTypes.SSF_STREAM_VERIFICATION.equals(this.eventType);
    }

    /**
     * @return whether this is the stream updated event
     */
    public boolean isUpdated() {
        return SsfEventTypes.SSF_STREAM_UPDATED.equals(this.eventType);
    }

    /**
     * @return the {@code state} of a verification event, {@code null} if absent
     */
    public String state() {
        return string("state");
    }

    /**
     * @return the {@code status} of a stream updated event, {@code null} if absent
     */
    public String status() {
        return string("status");
    }

    /**
     * @return the {@code reason} of a stream updated event, {@code null} if absent
     */
    public String reason() {
        return string("reason");
    }

    private String string(String name) {
        return (this.payload.get(name) instanceof String value) ? value : null;
    }

    private static boolean isStreamEvent(String eventType) {
        return SsfEventTypes.SSF_STREAM_VERIFICATION.equals(eventType)
                || SsfEventTypes.SSF_STREAM_UPDATED.equals(eventType);
    }

}
