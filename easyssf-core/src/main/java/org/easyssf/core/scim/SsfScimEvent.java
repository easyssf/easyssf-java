package org.easyssf.core.scim;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * A SCIM Event (RFC 9967) of a SET, with typed access to the common payload attributes of
 * section 2.2: the resource as {@code data} in {@code full} mode, the modified
 * {@code attributes} in {@code notice} mode, and the ETag {@code version} of the resource
 * after the event. The {@code txn} that groups the SETs of one transaction is a claim of
 * the {@link SsfEventToken}.
 *
 * <p>
 * A SET may carry several SCIM Events; RFC 9967 then has them arise from the same change
 * of the same resource, so they share the {@link #subject()}.
 *
 * @param eventType the event type URI
 * @param operation what the event reports
 * @param subject the SCIM resource the event is about, {@code null} if the {@code sub_id}
 * of the SET is not a {@code scim} subject identifier (which RFC 9967 requires)
 * @param payload the event payload as received
 */
public record SsfScimEvent(
        String eventType,
        SsfScimOperation operation,
        SsfScimSubject subject,
        Map<String, Object> payload
) implements SsfEvent {

    public SsfScimEvent {
        SsfAssert.notNull(eventType, "eventType must not be null");
        SsfAssert.notNull(operation, "operation must not be null");
        payload = SsfCollections.copyOf((payload != null) ? payload : Map.of());
    }

    /**
     * @param eventType the event type URI or alias
     * @param subject the SCIM subject of the SET, may be {@code null}
     * @param payload the event payload, may be {@code null}
     * @return the event, {@code null} if the event type is not one of SCIM Events
     */
    public static SsfScimEvent of(String eventType, SsfScimSubject subject, Map<String, Object> payload) {
        SsfScimOperation operation = SsfScimOperation.of(eventType);
        if (operation == null) {
            return null;
        }
        return new SsfScimEvent(SsfEventTypes.resolve(eventType), operation, subject, payload);
    }

    /**
     * Starts a SCIM Event (RFC 9967), for whoever publishes one: a method for each member
     * this record reads, under the same name. Unlike
     * {@link #of(String, SsfScimSubject, Map)} it refuses an event type that is none of
     * SCIM Events, so that a typo does not become {@code null}.
     * @param eventType the event type URI or alias
     * @param subject the SCIM resource the event is about, which is the {@code sub_id} of
     * its SET (RFC 9967, section 2.1)
     * @throws IllegalArgumentException if the event type is not one of SCIM Events
     */
    public static Builder builder(String eventType, SsfScimSubject subject) {
        SsfScimOperation operation = SsfScimOperation.of(eventType);
        SsfAssert.isTrue(operation != null, "'" + eventType + "' is not an event type of SCIM Events");
        SsfAssert.notNull(subject, "subject must not be null");
        return new Builder(SsfEventTypes.resolve(eventType), operation, subject);
    }

    /**
     * The SCIM Events of a SET, in the order of its {@code events} claim.
     * @param eventToken a verified SET
     * @return the SCIM Events, empty if the SET carries none
     */
    @SuppressWarnings("unchecked")
    public static List<SsfScimEvent> in(SsfEventToken eventToken) {
        SsfAssert.notNull(eventToken, "eventToken must not be null");
        SsfScimSubject subject = SsfScimSubject.from(SsfSubject.from(eventToken.subjectId()));
        List<SsfScimEvent> events = new ArrayList<>();
        for (Map.Entry<String, Object> entry : eventToken.events().entrySet()) {
            SsfScimOperation operation = SsfScimOperation.of(entry.getKey());
            if (operation != null) {
                Map<String, Object> payload = (entry.getValue() instanceof Map<?, ?> map) ? (Map<String, Object>) map
                        : Map.of();
                events.add(new SsfScimEvent(entry.getKey(), operation, subject, payload));
            }
        }
        return List.copyOf(events);
    }

    /**
     * Whether the payload carries the resource as {@link #data()}: the event type ends in
     * {@code :full}.
     */
    public boolean isFull() {
        return this.eventType.endsWith(":full");
    }

    /**
     * Whether the payload only names the modified {@link #attributes()}: the event type
     * ends in {@code :notice}. A receiver may fetch the resource from the SCIM service
     * provider with a GET of the subject's uri.
     */
    public boolean isNotice() {
        return this.eventType.endsWith(":notice");
    }

    /**
     * @return the {@code data} of a {@code full} event: the representation of the created
     * or replaced resource, or the {@code PatchOp} applied; {@code null} if absent
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> data() {
        return (this.payload.get("data") instanceof Map<?, ?> data) ? (Map<String, Object>) data : null;
    }

    /**
     * @return the {@code attributes} of a {@code notice} event: the paths of the
     * attributes created, modified or removed; empty if absent
     */
    public List<String> attributes() {
        if (!(this.payload.get("attributes") instanceof List<?> attributes)) {
            return List.of();
        }
        return attributes.stream().filter(String.class::isInstance).map(String.class::cast).toList();
    }

    /**
     * @return the ETag {@code version} of the resource after the event, {@code null} if
     * absent
     */
    public String version() {
        return string("version");
    }

    /**
     * @return the HTTP {@code method} of the request an
     * {@link SsfScimOperation#ASYNC_RESPONSE} reports on, {@code null} for other events
     */
    public String method() {
        return string("method");
    }

    /**
     * @return the HTTP {@code status} of the request an
     * {@link SsfScimOperation#ASYNC_RESPONSE} reports on, as a string like the SCIM bulk
     * response has it; {@code null} for other events
     */
    public String status() {
        return string("status");
    }

    /**
     * @return the SCIM error {@code response} of a failed request an
     * {@link SsfScimOperation#ASYNC_RESPONSE} reports on, with {@code scimType} and
     * {@code detail}; {@code null} if the request succeeded or for other events
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> response() {
        return (this.payload.get("response") instanceof Map<?, ?> response) ? (Map<String, Object>) response : null;
    }

    private String string(String name) {
        Object value = this.payload.get(name);
        return (value != null) ? value.toString() : null;
    }

    /**
     * Builds an {@link SsfScimEvent}. A member that is not set is left out.
     */
    public static final class Builder {

        private final String eventType;

        private final SsfScimOperation operation;

        private final SsfScimSubject subject;

        private final Map<String, Object> payload = new LinkedHashMap<>();

        private Builder(String eventType, SsfScimOperation operation, SsfScimSubject subject) {
            this.eventType = eventType;
            this.operation = operation;
            this.subject = subject;
        }

        /**
         * @param data the resource, or the part of it the event carries ({@code data}),
         * see {@link SsfScimEvent#data()}
         */
        public Builder data(Map<String, Object> data) {
            return member("data", data);
        }

        /**
         * @param attributes the names of the attributes that changed
         * ({@code attributes}), see {@link SsfScimEvent#attributes()}
         */
        public Builder attributes(Collection<String> attributes) {
            return member("attributes", (attributes != null) ? List.copyOf(attributes) : null);
        }

        /**
         * @param version {@code version}, see {@link SsfScimEvent#version()}
         */
        public Builder version(String version) {
            return member("version", version);
        }

        /**
         * @param method {@code method}, see {@link SsfScimEvent#method()}
         */
        public Builder method(String method) {
            return member("method", method);
        }

        /**
         * @param status {@code status}, see {@link SsfScimEvent#status()}
         */
        public Builder status(String status) {
            return member("status", status);
        }

        /**
         * @param response {@code response}, see {@link SsfScimEvent#response()}
         */
        public Builder response(Map<String, Object> response) {
            return member("response", response);
        }

        /**
         * Sets a member the builder has no method for, or one the other side agreed on.
         * @param name the name of the member
         * @param value its value, {@code null} to leave it out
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

        public SsfScimEvent build() {
            return new SsfScimEvent(this.eventType, this.operation, this.subject, this.payload);
        }

    }

}
