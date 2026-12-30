package org.easyssf.core.event;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
     * Builds an event of a type easyssf has no model of, member by member.
     * @param eventType the event type, as URI or as an alias that is registered
     */
    public static Builder builder(String eventType) {
        SsfAssert.hasText(eventType, "eventType must not be empty");
        return new Builder(SsfEventTypes.resolve(eventType));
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

    /**
     * Builds a {@link SsfGenericEvent}. Besides {@link #member(String, Object)} for any
     * member it has the members CAEP 1.0, section 2 defines for all its events, which
     * other profiles take over for theirs: when the event happened, who caused it, and
     * why, for administrators and for users.
     */
    public static final class Builder {

        private final String eventType;

        private final Map<String, Object> payload = new LinkedHashMap<>();

        private Builder(String eventType) {
            this.eventType = eventType;
        }

        /**
         * @param eventTimestamp when the event happened ({@code event_timestamp}), which
         * is written in seconds since the epoch
         */
        public Builder eventTimestamp(Instant eventTimestamp) {
            return member("event_timestamp", SsfEventTimestamps.toSeconds(eventTimestamp));
        }

        /**
         * @param initiatingEntity who invoked the event ({@code initiating_entity})
         */
        public Builder initiatingEntity(SsfInitiatingEntity initiatingEntity) {
            return member(SsfInitiatingEntity.CLAIM, (initiatingEntity != null) ? initiatingEntity.value() : null);
        }

        /**
         * Adds the reason for administrators in a language ({@code reason_admin}); call
         * it once per language.
         * @param languageTag a BCP 47 language tag, such as {@code en}
         * @param reason the reason in that language
         */
        public Builder reasonAdmin(String languageTag, String reason) {
            return localized("reason_admin", languageTag, reason);
        }

        /**
         * Adds the reason for display to the end user in a language
         * ({@code reason_user}); call it once per language.
         * @param languageTag a BCP 47 language tag, such as {@code en}
         * @param reason the reason in that language
         */
        public Builder reasonUser(String languageTag, String reason) {
            return localized("reason_user", languageTag, reason);
        }

        /**
         * @param name the name of a member of the event
         * @param value its value as JSON has it: a string, a number, a boolean, a list or
         * a map of these; {@code null} to take the member out
         */
        public Builder member(String name, Object value) {
            SsfAssert.hasText(name, "name must not be empty");
            if (value != null) {
                this.payload.put(name, value);
            }
            else {
                this.payload.remove(name);
            }
            return this;
        }

        /**
         * @param members members of the event by their names, added to the ones given
         * before; {@code null} for none
         */
        public Builder members(Map<String, ?> members) {
            if (members != null) {
                members.forEach(this::member);
            }
            return this;
        }

        private Builder localized(String name, String languageTag, String reason) {
            SsfAssert.hasText(languageTag, "languageTag must not be empty");
            SsfAssert.hasText(reason, "reason must not be empty");
            // A previous member() may have supplied a shared or unmodifiable map.
            Map<Object, Object> byLanguage = (this.payload.get(name) instanceof Map<?, ?> map)
                    ? new LinkedHashMap<>(map) : new LinkedHashMap<>();
            byLanguage.put(languageTag, reason);
            this.payload.put(name, byLanguage);
            return this;
        }

        public SsfGenericEvent build() {
            return new SsfGenericEvent(this.eventType, this.payload);
        }

    }

}
