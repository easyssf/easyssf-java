package org.easyssf.core.stream;

import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;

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

    private SsfStreamRequest(SsfStreamDelivery delivery, List<String> eventsRequested, String description) {
        this.delivery = delivery;
        this.eventsRequested = eventsRequested;
        this.description = description;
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
            builder.eventsRequested(values.stream().map(String.class::cast).toList());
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
     * that cannot be read counts as not named.
     * @param claims a stream configuration or a request, may be {@code null}
     */
    public static SsfStreamRequest from(Map<String, Object> claims) {
        if (claims == null) {
            return builder().build();
        }
        Builder builder = builder().delivery(SsfStreamDelivery.from(claims.get("delivery")));
        if (claims.get("events_requested") instanceof Collection<?> values) {
            builder.eventsRequested(values.stream().filter(String.class::isInstance).map(String.class::cast).toList());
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
     * This request with what the given one names in place of what this one holds: the
     * outcome of an update (SSF 1.0, section 8.1.1.3). The delivery is replaced as a
     * whole.
     */
    public SsfStreamRequest merge(SsfStreamRequest changes) {
        SsfAssert.notNull(changes, "changes must not be null");
        return new SsfStreamRequest((changes.delivery != null) ? changes.delivery : this.delivery,
                (changes.eventsRequested != null) ? changes.eventsRequested : this.eventsRequested,
                (changes.description != null) ? changes.description : this.description);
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
                + ", description=" + this.description + "]";
    }

    /**
     * Builds a {@link SsfStreamRequest}; what is not set is not named by the request.
     */
    public static final class Builder {

        private SsfStreamDelivery delivery;

        private List<String> eventsRequested;

        private String description;

        private Builder() {
        }

        /**
         * @param delivery how the SETs are delivered, {@code null} to leave it open
         */
        public Builder delivery(SsfStreamDelivery delivery) {
            this.delivery = delivery;
            return this;
        }

        /**
         * @param eventsRequested the requested event types (alias or URI), {@code null}
         * to leave it open
         */
        public Builder eventsRequested(Collection<String> eventsRequested) {
            this.eventsRequested = (eventsRequested != null)
                    ? eventsRequested.stream().map(SsfEventTypes::resolve).distinct().toList() : null;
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

        public SsfStreamRequest build() {
            return new SsfStreamRequest(this.delivery, this.eventsRequested, this.description);
        }

    }

}
