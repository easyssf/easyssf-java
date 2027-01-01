package org.easyssf.core.stream;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;
import org.easyssf.core.support.SsfTypeUtil;

/**
 * The configuration of an event stream (SSF 1.0, section 8.1.1) as a transmitter returns
 * it: what the transmitter supplies ({@code stream_id}, {@code iss}, {@code aud},
 * {@code events_supported}, {@code events_delivered}, ...) together with what the
 * receiver asked for, see {@link #request()}.
 *
 * <p>
 * A receiver {@link #from(Map) reads} one, leniently. A transmitter
 * {@link #builder(SsfStreamRequest) builds} one from the {@link SsfStreamRequest} of the
 * receiver.
 *
 * @param claims all members of the stream configuration
 */
public record SsfStreamConfiguration(Map<String, Object> claims) {

    /**
     * @param claims the members of the stream configuration, may be {@code null}
     */
    public SsfStreamConfiguration {
        claims = SsfCollections.copyOf((claims != null) ? claims : Map.of());
    }

    /**
     * What a receiver asks of a stream the transmitter pushes events to.
     * @deprecated use {@link SsfStreamRequest#push}: what a receiver asks for is a
     * {@link SsfStreamRequest}. Kept for code written for 0.9.0 and removed in a release
     * after 0.10.0.
     */
    @Deprecated(since = "0.10.0", forRemoval = true)
    public static SsfStreamConfiguration push(URI endpointUrl, String authorizationHeader,
            Collection<String> eventsRequested, String description) {
        return new SsfStreamConfiguration(
                SsfStreamRequest.push(endpointUrl, authorizationHeader, eventsRequested, description).claims());
    }

    /**
     * What a receiver asks of a stream it polls events from.
     * @deprecated use {@link SsfStreamRequest#poll}: what a receiver asks for is a
     * {@link SsfStreamRequest}. Kept for code written for 0.9.0 and removed in a release
     * after 0.10.0.
     */
    @Deprecated(since = "0.10.0", forRemoval = true)
    public static SsfStreamConfiguration poll(Collection<String> eventsRequested, String description) {
        return new SsfStreamConfiguration(SsfStreamRequest.poll(eventsRequested, description).claims());
    }

    /**
     * Reads a stream configuration a transmitter sent. Nothing is checked: a member that
     * is missing or of another type reads as absent.
     * @param claims the members of the stream configuration, may be {@code null}
     */
    public static SsfStreamConfiguration from(Map<String, Object> claims) {
        return new SsfStreamConfiguration(claims);
    }

    /**
     * Starts the configuration of a stream a transmitter creates or changes for the
     * request of a receiver.
     * @param request what the receiver supplied
     */
    public static Builder builder(SsfStreamRequest request) {
        SsfAssert.notNull(request, "request must not be null");
        return new Builder(request);
    }

    public String streamId() {
        return (this.claims.get("stream_id") instanceof String value) ? value : null;
    }

    public String issuer() {
        return (this.claims.get("iss") instanceof String value) ? value : null;
    }

    /**
     * The audiences of the SETs of this stream, empty if unknown.
     */
    public List<String> audience() {
        Object audience = this.claims.get("aud");
        return (audience instanceof String value) ? List.of(value) : SsfTypeUtil.strings(audience);
    }

    public List<String> eventsSupported() {
        return SsfTypeUtil.strings(this.claims.get("events_supported"));
    }

    public List<String> eventsRequested() {
        return SsfTypeUtil.strings(this.claims.get("events_requested"));
    }

    public List<String> eventsDelivered() {
        return SsfTypeUtil.strings(this.claims.get("events_delivered"));
    }

    public String description() {
        return (this.claims.get("description") instanceof String value) ? value : null;
    }

    /**
     * How the SETs are delivered, {@code null} if the configuration does not say.
     */
    public SsfStreamDelivery delivery() {
        return SsfStreamDelivery.from(this.claims.get("delivery"));
    }

    /**
     * The identifier of the delivery method, see {@link SsfDeliveryMethod#uri()}.
     */
    public String deliveryMethod() {
        SsfStreamDelivery delivery = delivery();
        return (delivery != null) ? delivery.method() : null;
    }

    /**
     * The push endpoint of the receiver or the poll endpoint of the transmitter.
     */
    public URI deliveryEndpointUrl() {
        SsfStreamDelivery delivery = delivery();
        return (delivery != null) ? delivery.endpointUrl() : null;
    }

    /**
     * How long a receiver has to wait between two verification requests
     * ({@code min_verification_interval}, in seconds), {@code null} if the transmitter
     * does not say.
     */
    public Duration minVerificationInterval() {
        return seconds("min_verification_interval");
    }

    /**
     * After how long without activity of the receiver the transmitter may pause, disable
     * or delete the stream ({@code inactivity_timeout}, in seconds), {@code null} if the
     * transmitter does not say.
     */
    public Duration inactivityTimeout() {
        return seconds("inactivity_timeout");
    }

    /**
     * The part of this configuration a receiver supplied.
     */
    public SsfStreamRequest request() {
        return SsfStreamRequest.from(this.claims);
    }

    /**
     * Whether this stream is what the receiver asks for, so that there is nothing to
     * update: the SETs go the {@link SsfStreamDelivery#hasSameTargetAs same way}, the
     * same events are requested and the transmitter is known to send the
     * {@code Authorization} header the receiver expects. A transmitter that does not
     * return the header, as it is a secret, leaves that open, and the stream does not
     * satisfy a request that names one: a header that was changed since the stream was
     * created would otherwise never reach the transmitter. The same holds for the
     * {@link SsfStreamRequest#additionalProperties() additional properties} of the
     * request and of its delivery: each has to be there with the value that is asked for,
     * and a transmitter that does not return one leaves the stream unsatisfied. The
     * description is not compared.
     * @param request what the receiver wants; what it does not name is not compared
     */
    public boolean satisfies(SsfStreamRequest request) {
        SsfAssert.notNull(request, "request must not be null");
        SsfStreamDelivery delivery = delivery();
        SsfStreamDelivery requested = request.delivery().orElse(null);
        if (requested != null) {
            if (!requested.hasSameTargetAs(delivery)) {
                return false;
            }
            String header = requested.authorizationHeader();
            // a secret: compared without saying how much of it is the same by the time
            // it takes
            if (header != null && !sameSecret(header, delivery.authorizationHeader())) {
                return false;
            }
            if (!holds(SsfTypeUtil.asMap(this.claims.get("delivery")), requested.additionalProperties())) {
                return false;
            }
        }
        if (!holds(this.claims, request.additionalProperties())) {
            return false;
        }
        return request.eventsRequested()
            .map((events) -> eventTypes(events).equals(eventTypes(eventsRequested())))
            .orElse(true);
    }

    private static boolean sameSecret(String expected, String actual) {
        return actual != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Compares the members a transmitter supplies that the given claims hold with the
     * ones of this configuration: {@code iss}, {@code aud}, {@code events_supported} and
     * {@code events_delivered}. A receiver may send them back with an update or replace,
     * but they have to match (SSF 1.0, sections 8.1.1.3 and 8.1.1.4).
     * @param claims the body of the request
     * @return the name of the first member that does not match, {@code null} if all do
     */
    public String mismatchOfTransmitterSupplied(Map<String, Object> claims) {
        SsfAssert.notNull(claims, "claims must not be null");
        SsfStreamConfiguration other = from(claims);
        if (claims.containsKey("iss") && !Objects.equals(issuer(), other.issuer())) {
            return "iss";
        }
        if (claims.containsKey("aud") && !audience().equals(other.audience())) {
            return "aud";
        }
        if (claims.containsKey("events_supported") && !eventsSupported().equals(other.eventsSupported())) {
            return "events_supported";
        }
        if (claims.containsKey("events_delivered") && !eventsDelivered().equals(other.eventsDelivered())) {
            return "events_delivered";
        }
        return null;
    }

    private static boolean holds(Map<String, Object> members, Map<String, Object> expected) {
        for (Map.Entry<String, Object> member : expected.entrySet()) {
            // what is asked for is never null, see SsfStreamDelivery and
            // SsfStreamRequest,
            // so a member the transmitter leaves out or returns as null is another value
            if (!sameJson(member.getValue(), members.get(member.getKey()))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether two values are the same in JSON: a number that was sent as 10 may have been
     * read as an {@code Integer}, a {@code Long} or a {@code Double}.
     */
    private static boolean sameJson(Object expected, Object actual) {
        if (expected instanceof Number first && actual instanceof Number second) {
            try {
                return new BigDecimal(first.toString()).compareTo(new BigDecimal(second.toString())) == 0;
            }
            catch (NumberFormatException ex) {
                // not a finite number
                return first.equals(second);
            }
        }
        if (expected instanceof Map<?, ?> first && actual instanceof Map<?, ?> second) {
            if (first.size() != second.size()) {
                return false;
            }
            for (Map.Entry<?, ?> member : first.entrySet()) {
                if (!second.containsKey(member.getKey()) || !sameJson(member.getValue(), second.get(member.getKey()))) {
                    return false;
                }
            }
            return true;
        }
        if (expected instanceof Collection<?> first && actual instanceof Collection<?> second) {
            if (first.size() != second.size()) {
                return false;
            }
            Iterator<?> others = second.iterator();
            for (Object element : first) {
                if (!sameJson(element, others.next())) {
                    return false;
                }
            }
            return true;
        }
        return Objects.equals(expected, actual);
    }

    private Duration seconds(String name) {
        return (this.claims.get(name) instanceof Number seconds && seconds.longValue() >= 0)
                ? Duration.ofSeconds(seconds.longValue()) : null;
    }

    private static Set<String> eventTypes(List<String> eventTypes) {
        Set<String> uris = new HashSet<>();
        eventTypes.forEach((eventType) -> uris.add(SsfEventTypes.resolve(eventType)));
        return uris;
    }

    /**
     * Without the {@code Authorization} header of the delivery, which is a secret.
     */
    @Override
    public String toString() {
        return "SsfStreamConfiguration[streamId=" + streamId() + ", issuer=" + issuer() + ", audience=" + audience()
                + ", delivery=" + delivery() + ", eventsDelivered=" + eventsDelivered() + "]";
    }

    /**
     * Builds the configuration of a stream from the request of a receiver and what the
     * transmitter supplies.
     */
    public static final class Builder {

        private final SsfStreamRequest request;

        private String streamId;

        private String issuer;

        private List<String> audience = List.of();

        private List<String> eventsSupported = List.of();

        private List<String> eventsDelivered;

        private SsfStreamDelivery delivery;

        private Duration minVerificationInterval;

        private Duration inactivityTimeout;

        private Builder(SsfStreamRequest request) {
            this.request = request;
            this.delivery = request.delivery().orElseGet(SsfStreamDelivery::poll);
        }

        public Builder streamId(String streamId) {
            this.streamId = streamId;
            return this;
        }

        /**
         * @param issuer the issuer of the transmitter
         */
        public Builder issuer(String issuer) {
            this.issuer = issuer;
            return this;
        }

        /**
         * @param audience the audiences of the SETs of the stream
         */
        public Builder audience(Collection<String> audience) {
            this.audience = List.copyOf(audience);
            return this;
        }

        /**
         * @param eventsSupported the event types the transmitter can send (alias or URI)
         */
        public Builder eventsSupported(Collection<String> eventsSupported) {
            this.eventsSupported = eventsSupported.stream().map(SsfEventTypes::resolve).distinct().toList();
            return this;
        }

        /**
         * @param eventsDelivered the event types the stream delivers (alias or URI). By
         * default those of the requested ones the transmitter supports, and all it
         * supports for a request that names none.
         */
        public Builder eventsDelivered(Collection<String> eventsDelivered) {
            this.eventsDelivered = eventsDelivered.stream().map(SsfEventTypes::resolve).distinct().toList();
            return this;
        }

        /**
         * @param delivery the delivery of the stream, in place of the one the receiver
         * asked for: with the poll endpoint of the transmitter. By default what the
         * receiver asked for, polling if it did not say.
         */
        public Builder delivery(SsfStreamDelivery delivery) {
            SsfAssert.notNull(delivery, "delivery must not be null");
            this.delivery = delivery;
            return this;
        }

        public Builder minVerificationInterval(Duration minVerificationInterval) {
            this.minVerificationInterval = minVerificationInterval;
            return this;
        }

        public Builder inactivityTimeout(Duration inactivityTimeout) {
            this.inactivityTimeout = inactivityTimeout;
            return this;
        }

        /**
         * @return the configuration as the transmitter returns it. The
         * {@code Authorization} header of a push delivery is a secret of the receiver and
         * left out; the transmitter keeps it with the request.
         */
        public SsfStreamConfiguration build() {
            SsfAssert.hasText(this.streamId, "streamId must not be empty");
            SsfAssert.hasText(this.issuer, "issuer must not be empty");
            List<String> requested = this.request.eventsRequested().orElse(null);
            List<String> delivered = this.eventsDelivered;
            if (delivered == null) {
                delivered = (requested != null) ? requested.stream().filter(this.eventsSupported::contains).toList()
                        : this.eventsSupported;
            }
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("stream_id", this.streamId);
            claims.put("iss", this.issuer);
            claims.put("aud", this.audience);
            claims.put("delivery", this.delivery.withoutAuthorizationHeader().claims());
            claims.put("events_supported", this.eventsSupported);
            if (requested != null) {
                claims.put("events_requested", requested);
            }
            claims.put("events_delivered", delivered);
            this.request.description().ifPresent((description) -> claims.put("description", description));
            if (this.minVerificationInterval != null) {
                claims.put("min_verification_interval", this.minVerificationInterval.toSeconds());
            }
            if (this.inactivityTimeout != null) {
                claims.put("inactivity_timeout", this.inactivityTimeout.toSeconds());
            }
            return new SsfStreamConfiguration(claims);
        }

    }

}
