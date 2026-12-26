package org.easyssf.core.event;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * An event of any type, for the types easyssf has no model of: the events of an
 * application or of a profile that is not known here. It has a type and members, and no
 * accessors for them.
 *
 * @param eventType the event type, a URI
 * @param payload the members of the event
 */
public record SsfGenericEvent(
        String eventType,
        Map<String, Object> payload
) implements SsfEvent {

    public SsfGenericEvent {
        SsfAssert.hasText(eventType, "eventType must not be empty");
        payload = SsfCollections.copyOf(payload);
    }

    /**
     * @param eventType the event type, as URI or as an alias that is registered
     * @param payload the members of the event, {@code null} for none
     */
    public static SsfGenericEvent of(String eventType, Map<String, Object> payload) {
        SsfAssert.hasText(eventType, "eventType must not be empty");
        return new SsfGenericEvent(SsfEventTypes.resolve(eventType), payload);
    }

    /**
     * All events of a SET, whatever their type, in the order of its {@code events} claim.
     * @param eventToken a verified SET
     */
    @SuppressWarnings("unchecked")
    public static List<SsfGenericEvent> in(SsfEventToken eventToken) {
        SsfAssert.notNull(eventToken, "eventToken must not be null");
        List<SsfGenericEvent> events = new ArrayList<>();
        eventToken.events()
            .forEach((eventType, payload) -> events.add(new SsfGenericEvent(eventType,
                    (payload instanceof Map<?, ?> map) ? (Map<String, Object>) map : Map.of())));
        return List.copyOf(events);
    }

}
