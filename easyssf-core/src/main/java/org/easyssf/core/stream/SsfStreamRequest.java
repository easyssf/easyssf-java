package org.easyssf.core.stream;

import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * What a receiver supplies for an event stream (SSF 1.0, section 8.1.1, the members
 * marked Receiver-Supplied): how the SETs are delivered, which events it asks for and a
 * description. It is the body of a request to create (section 8.1.1.1), update (section
 * 8.1.1.3) or replace (section 8.1.1.4) a stream; the transmitter answers with a
 * {@link SsfStreamConfiguration}.
 *
 * <p>
 * Every member is optional, and one that is not named is not the same as an empty one: an
 * update changes only what it names.
 */
public final class SsfStreamRequest {

    private final SsfStreamDelivery delivery;

    private final List<String> eventsRequested;

    private final String description;

    private final Map<String, Object> additionalProperties;

    /**
     * The members of a stream configuration the specification defines (SSF 1.0, section
     * 8.1.1), which are no additional properties.
     */
    private static final Set<String> KNOWN_PROPERTIES = Set.of("stream_id", "iss", "aud", "events_supported",
            "events_requested", "events_delivered", "delivery", "min_verification_interval", "inactivity_timeout",
            "description");

    private SsfStreamRequest(SsfStreamDelivery delivery, List<String> eventsRequested, String description,
            Map<String, Object> additionalProperties) {
        this.delivery = delivery;
        this.eventsRequested = eventsRequested;
        this.description = description;
        this.additionalProperties = SsfCollections.copyOf(additionalProperties);
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * A stream the transmitter pushes events to.
     * @param endpointUrl the push endpoint of the receiver, as the transmitter reaches it
     * @param authorizationHeader the {@code Authorization} header the transmitter has to
     * send, may be {@code null}
     * @param eventsRequested the requested event types (alias or URI)
     * @param description describes the stream, may be {@code null}
     */
    public static SsfStreamRequest push(URI endpointUrl, String authorizationHeader, Collection<String> eventsRequested,
            String description) {
        return builder().delivery(SsfStreamDelivery.push(endpointUrl).withAuthorizationHeader(authorizationHeader))
            .eventsRequested(eventsRequested)
            .description(description)
            .build();
    }

    /**
     * A stream the receiver polls events from.
     * @param eventsRequested the requested event types (alias or URI)
     * @param description describes the stream, may be {@code null}
     */
    public static SsfStreamRequest poll(Collection<String> eventsRequested, String description) {
        return builder().delivery(SsfStreamDelivery.poll())
            .eventsRequested(eventsRequested)
            .description(description)
            .build();
    }

    /**
     * Reads what a receiver sent, strictly: for a transmitter, which has to refuse what
     * it cannot read. Members a receiver does not supply ({@code stream_id}, {@code iss},
     * ...) are not looked at.
     * @param claims the body of the request
     * @throws SsfStreamRequestException if a member is of the wrong type, see
     * {@link SsfStreamDelivery#parse(Object)} for the delivery
     */
    public static SsfStreamRequest parse(Map<String, Object> claims) {
        SsfAssert.notNull(claims, "claims must not be null");
        Builder builder = builder();
        if (claims.get("delivery") != null) {
            builder.delivery(SsfStreamDelivery.parse(claims.get("delivery")));
        }
        Object events = claims.get("events_requested");
        if (events != null) {
            if (!(events instanceof Collection<?> values) || !values.stream().allMatch(String.class::isInstance)) {
                throw new SsfStreamRequestException("events_requested", "must be an array of strings");
            }
            builder.eventsRequested = asSent(values.stream().map(String.class::cast).toList());
        }
        Object description = claims.get("description");
        if (description != null) {
            if (!(description instanceof String value)) {
                throw new SsfStreamRequestException("description", "must be a string");
            }
            builder.description(value);
        }
        return builder.build();
    }

    /**
     * Reads the members a receiver supplies out of what a peer sent, leniently: a member
     * that cannot be read counts as not named. So does the endpoint of a delivery that
     * has user information, which no request is made with, see
     * {@link SsfStreamDelivery#push(java.net.URI)}: a transmitter may have kept such a
     * stream from before that was so, and reads its streams with this.
     * @param claims a stream configuration or a request, may be {@code null}
     */
    public static SsfStreamRequest from(Map<String, Object> claims) {
        if (claims == null) {
            return builder().build();
        }
        SsfStreamDelivery delivery = SsfStreamDelivery.from(claims.get("delivery"));
        if (delivery != null && delivery.endpointUrl() != null && delivery.endpointUrl().getRawUserInfo() != null) {
            delivery = new SsfStreamDelivery(delivery.method(), null, delivery.authorizationHeader());
        }
        Builder builder = builder().delivery(delivery);
        if (claims.get("events_requested") instanceof Collection<?> values) {
            builder.eventsRequested = asSent(
                    values.stream().filter(String.class::isInstance).map(String.class::cast).toList());
        }
        if (claims.get("description") instanceof String value) {
            builder.description(value);
        }
        return builder.build();
    }

    /**
     * How the SETs are delivered, empty if the request does not say. A transmitter
     * creates a stream without delivery as one that is polled.
     */
    public Optional<SsfStreamDelivery> delivery() {
        return Optional.ofNullable(this.delivery);
    }

    /**
     * The event types a peer named, as it sent them: an alias is the event type it stands
     * for, as it always was, and the name of an event family is no event type. Families
     * are for what an application says, see {@link Builder#eventsRequested(Collection)}.
     */
    private static List<String> asSent(List<String> eventsRequested) {
        return eventsRequested.stream().map(SsfEventTypes::resolve).distinct().toList();
    }

    /**
     * The event types the receiver asks for, as URIs; empty if the request does not say,
     * which is not the same as asking for none.
     */
    public Optional<List<String>> eventsRequested() {
        return Optional.ofNullable(this.eventsRequested);
    }

    public Optional<String> description() {
        return Optional.ofNullable(this.description);
    }

    /**
     * The members of the request the specification does not define, which a transmitter
     * defines for itself, by their names; empty if there are none. They are sent as they
     * are. What a peer sent is read without them, see {@link #from(Map)} and
     * {@link #parse(Map)}.
     */
    public Map<String, Object> additionalProperties() {
        return this.additionalProperties;
    }

    /**
     * This request with a member the specification does not define.
     * @param name the name of the member, none of the ones of a stream configuration
     * @param value its value as JSON has it: a string, a number, a boolean, a list or a
     * map of these; {@code null} to take the member out
     * @see Builder#property(String, Object)
     */
    public SsfStreamRequest withProperty(String name, Object value) {
        Builder builder = builder().delivery(this.delivery).description(this.description);
        builder.eventsRequested = this.eventsRequested;
        builder.additionalProperties.putAll(this.additionalProperties);
        return builder.property(name, value).build();
    }

    /**
     * This request with what the given one names in place of what this one holds: the
     * outcome of an update (SSF 1.0, section 8.1.1.3). The delivery is replaced as a
     * whole, and so is each additional property the given request names.
     */
    public SsfStreamRequest merge(SsfStreamRequest changes) {
        SsfAssert.notNull(changes, "changes must not be null");
        Map<String, Object> members = new LinkedHashMap<>(this.additionalProperties);
        members.putAll(changes.additionalProperties);
        return new SsfStreamRequest((changes.delivery != null) ? changes.delivery : this.delivery,
                (changes.eventsRequested != null) ? changes.eventsRequested : this.eventsRequested,
                (changes.description != null) ? changes.description : this.description, members);
    }

    /**
     * The members this request names, as they are sent.
     */
    public Map<String, Object> claims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        if (this.delivery != null) {
            claims.put("delivery", this.delivery.claims());
        }
        if (this.eventsRequested != null) {
            claims.put("events_requested", this.eventsRequested);
        }
        if (this.description != null) {
            claims.put("description", this.description);
        }
        claims.putAll(this.additionalProperties);
        return claims;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SsfStreamRequest request && claims().equals(request.claims());
    }

    @Override
    public int hashCode() {
        return claims().hashCode();
    }

    /**
     * Without the {@code Authorization} header of the delivery, which is a secret.
     */
    @Override
    public String toString() {
        return "SsfStreamRequest[delivery=" + this.delivery + ", eventsRequested=" + this.eventsRequested
                + ", description=" + this.description + ", additionalProperties=" + this.additionalProperties.keySet()
                + "]";
    }

    /**
     * Builds a {@link SsfStreamRequest}; what is not set is not named by the request.
     */
    public static final class Builder {

        private SsfStreamDelivery delivery;

        private List<String> eventsRequested;

        private String description;

        private final Map<String, Object> additionalProperties = new LinkedHashMap<>();

        private Builder() {
        }

        /**
         * @param delivery how the SETs are delivered, {@code null} to leave it open
         */
        public Builder delivery(SsfStreamDelivery delivery) {
            // also for a delivery that was made with its constructor: what a receiver
            // asks a transmitter to push to has no user information, see
            // SsfStreamDelivery.push
            SsfAssert.isTrue(
                    delivery == null || delivery.endpointUrl() == null
                            || delivery.endpointUrl().getRawUserInfo() == null,
                    "The endpoint of the delivery must not have user information");
            this.delivery = delivery;
            return this;
        }

        /**
         * @param eventsRequested the requested event types (alias or URI), {@code null}
         * to leave it open
         */
        public Builder eventsRequested(Collection<String> eventsRequested) {
            // an alias, a URI, or the name of an event family for all its event types
            this.eventsRequested = (eventsRequested != null) ? SsfEventTypes.resolveAll(eventsRequested) : null;
            return this;
        }

        /**
         * @param eventsRequested the requested event types (alias or URI)
         */
        public Builder eventsRequested(String... eventsRequested) {
            return eventsRequested(List.of(eventsRequested));
        }

        /**
         * @param description describes the stream, {@code null} to leave it open
         */
        public Builder description(String description) {
            this.description = description;
            return this;
        }

        /**
         * Adds a member the specification does not define, an extension a transmitter
         * offers for itself. It is sent as it is, with a create, an update and a replace
         * alike.
         * @param name the name of the member, none of the ones of a stream configuration
         * (SSF 1.0, section 8.1.1); a URI the transmitter owns is a name nobody else uses
         * @param value its value as JSON has it: a string, a number, a boolean, a list or
         * a map of these; {@code null} to take the member out
         * @throws IllegalArgumentException if the name is one the specification defines
         */
        public Builder property(String name, Object value) {
            SsfAssert.hasText(name, "name must not be empty");
            SsfAssert.isTrue(!KNOWN_PROPERTIES.contains(name),
                    "'" + name + "' is a property of a stream configuration, no additional one");
            if (value != null) {
                this.additionalProperties.put(name, value);
            }
            else {
                this.additionalProperties.remove(name);
            }
            return this;
        }

        public SsfStreamRequest build() {
            return new SsfStreamRequest(this.delivery, this.eventsRequested, this.description,
                    this.additionalProperties);
        }

    }

}
