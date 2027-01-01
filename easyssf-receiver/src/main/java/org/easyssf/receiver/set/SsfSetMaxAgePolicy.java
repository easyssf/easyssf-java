package org.easyssf.receiver.set;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;

import org.easyssf.core.event.SsfEventFamily;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;

/**
 * Refuses a SET that was issued longer ago ({@code iat}) than its events may be old: by
 * the event type, by the namespace its URI starts with, by the family of the event type,
 * or for every event. What is said of an event type comes before what is said of a
 * namespace, the longest first, that before its family, and that before what holds for
 * all; an event nothing is said of may have any age. A namespace is how the event types
 * of a profile this library has no family for are named together, those of an application
 * as well. A SET with several events is held to the shortest of their ages. A SET that is
 * too old is refused with {@code invalid_request}.
 *
 * <p>
 * RFC 8417 does not limit the age of a SET, and a transmitter delivers one again that
 * could not be delivered, for hours or days, with the {@code iat} it had: a limit has to
 * be longer than the transmitter keeps trying, or SETs are lost that way. It is for
 * events that are worth nothing, or do harm, when they come late, and for profiles that
 * demand fresh ones. The age is taken as it is, without a clock skew: the limit is to be
 * chosen with room for one.
 */
public final class SsfSetMaxAgePolicy implements SsfSetPolicy {

    private final Duration maxAge;

    private final Map<SsfEventFamily, Duration> byFamily;

    private final Map<String, Duration> byEventType;

    /** by the start of an event type URI, the longest first */
    private final Map<String, Duration> byNamespace;

    private final Clock clock;

    private SsfSetMaxAgePolicy(Builder builder) {
        Map<String, Duration> namespaces = new TreeMap<>(
                Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));
        namespaces.putAll(builder.byNamespace);
        this.byNamespace = Collections.unmodifiableMap(namespaces);
        this.maxAge = builder.maxAge;
        this.byFamily = Map.copyOf(builder.byFamily);
        this.byEventType = Map.copyOf(builder.byEventType);
        this.clock = builder.clock;
    }

    /**
     * A policy that holds every SET to one age.
     * @param maxAge how long ago a SET may have been issued
     */
    public static SsfSetMaxAgePolicy of(Duration maxAge) {
        return builder().maxAge(maxAge).build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * How old a SET with an event of that type may be.
     * @param eventType the event type (alias or URI)
     * @return {@code null} for any age
     */
    public Duration maxAgeOf(String eventType) {
        String resolved = SsfEventTypes.resolve(eventType);
        Duration ofType = this.byEventType.get(resolved);
        if (ofType != null) {
            return ofType;
        }
        for (Map.Entry<String, Duration> namespace : this.byNamespace.entrySet()) {
            if (resolved.startsWith(namespace.getKey())) {
                return namespace.getValue();
            }
        }
        // of the families that have a limit, the one with the longest namespace: an
        // application may have registered one inside another
        SsfEventFamily family = null;
        for (SsfEventFamily limited : this.byFamily.keySet()) {
            if (resolved.startsWith(limited.namespace())
                    && (family == null || limited.namespace().length() > family.namespace().length())) {
                family = limited;
            }
        }
        return (family != null) ? this.byFamily.get(family) : this.maxAge;
    }

    /**
     * Whether nothing is said of any event, so that no SET is refused.
     */
    public boolean isEmpty() {
        return this.maxAge == null && this.byFamily.isEmpty() && this.byEventType.isEmpty()
                && this.byNamespace.isEmpty();
    }

    @Override
    public void check(SsfEventToken eventToken) {
        Duration shortest = null;
        String strictest = null;
        for (String eventType : eventToken.events().keySet()) {
            Duration maxAge = maxAgeOf(eventType);
            if (maxAge != null && (shortest == null || maxAge.compareTo(shortest) < 0)) {
                shortest = maxAge;
                strictest = eventType;
            }
        }
        Instant now = this.clock.instant();
        if (shortest != null && eventToken.iat().isBefore(now.minus(shortest))) {
            String alias = SsfEventTypes.aliasOf(strictest);
            throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_REQUEST,
                    "The SET was issued more than " + shortest + " ago, which is how old one with the event "
                            + ((alias != null) ? alias : strictest) + " may be");
        }
    }

    /**
     * Two policies that say the same of every event, by the same clock, are equal: an
     * integration that makes the policy of its configuration a second time can tell that
     * a verifier has it already.
     */
    @Override
    public boolean equals(Object other) {
        return other instanceof SsfSetMaxAgePolicy that && Objects.equals(this.maxAge, that.maxAge)
                && this.byFamily.equals(that.byFamily) && this.byEventType.equals(that.byEventType)
                && this.byNamespace.equals(that.byNamespace) && this.clock.equals(that.clock);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.maxAge, this.byFamily, this.byEventType, this.byNamespace, this.clock);
    }

    @Override
    public String toString() {
        return "SsfSetMaxAgePolicy[maxAge=" + this.maxAge + ", byFamily=" + this.byFamily + ", byEventType="
                + this.byEventType + ", byNamespace=" + this.byNamespace + "]";
    }

    /**
     * Builds a {@link SsfSetMaxAgePolicy}.
     */
    public static final class Builder {

        /** the scheme an absolute URI starts with (RFC 3986, section 3.1) */
        private static final Pattern URI_START = Pattern.compile("[A-Za-z][A-Za-z0-9+.-]*:");

        private Duration maxAge;

        private final Map<SsfEventFamily, Duration> byFamily = new LinkedHashMap<>();

        private final Map<String, Duration> byEventType = new LinkedHashMap<>();

        private final Map<String, Duration> byNamespace = new LinkedHashMap<>();

        private Clock clock = Clock.systemUTC();

        private Builder() {
        }

        /**
         * @param maxAge how old a SET may be whose events nothing else is said of,
         * {@code null} for any age
         */
        public Builder maxAge(Duration maxAge) {
            this.maxAge = positive(maxAge);
            return this;
        }

        /**
         * @param family a family of event types: CAEP, RISC, SCIM, the events about a
         * stream itself, or one that was {@link SsfEventFamily#register registered}
         * @param maxAge how old a SET with an event of that family may be
         */
        public Builder maxAge(SsfEventFamily family, Duration maxAge) {
            SsfAssert.notNull(family, "family must not be null");
            SsfAssert.notNull(maxAge, "maxAge must not be null");
            this.byFamily.put(family, positive(maxAge));
            return this;
        }

        /**
         * @param eventType an event type (alias or URI)
         * @param maxAge how old a SET with an event of that type may be
         */
        public Builder maxAge(String eventType, Duration maxAge) {
            SsfAssert.hasText(eventType, "eventType must not be empty");
            SsfAssert.notNull(maxAge, "maxAge must not be null");
            String resolved = SsfEventTypes.resolve(eventType);
            // an alias nobody registered would be a limit for nothing
            SsfAssert.isTrue(resolved.equals(SsfEventTypes.resolveName(resolved)),
                    "eventType must be an event type URI or an alias of one: " + eventType);
            this.byEventType.put(resolved, positive(maxAge));
            return this;
        }

        /**
         * @param namespace what the URIs of some event types start with: the event types
         * of a profile or of an application,
         * {@code https://schemas.openid.net/secevent/wise/event-type/} for instance
         * @param maxAge how old a SET with an event of such a type may be
         * @throws IllegalArgumentException for a namespace that does not start with the
         * scheme of a URI, {@code foo/} for instance, as it is the start of no event type
         */
        public Builder maxAgeOfNamespace(String namespace, Duration maxAge) {
            SsfAssert.hasText(namespace, "namespace must not be empty");
            SsfAssert.notNull(maxAge, "maxAge must not be null");
            // an event type is an absolute URI (RFC 8417, section 2.2), which starts
            // with a scheme (RFC 3986, section 3.1): what starts otherwise is the start
            // of no event type, and would be a limit for nothing
            SsfAssert.isTrue(URI_START.matcher(namespace).lookingAt(),
                    "namespace must be what absolute URIs start with, a scheme at least: '" + namespace + "'");
            this.byNamespace.put(namespace, positive(maxAge));
            return this;
        }

        /**
         * Says how old a SET may be by a name as a configuration has it, for an
         * integration that reads such names from its properties: the name of a family
         * ({@code caep}, {@code risc}, {@code scim}, {@code ssf} or a registered one, in
         * upper or lower case), what the URIs of some event types start with if it ends
         * with {@code /} or {@code :}, and an event type (alias or URI) otherwise.
         * @param name the family, namespace or event type
         * @param maxAge how old a SET with such an event may be
         * @see #maxAge(SsfEventFamily, Duration)
         * @see #maxAgeOfNamespace(String, Duration)
         * @see #maxAge(String, Duration)
         */
        public Builder maxAgeOf(String name, Duration maxAge) {
            SsfAssert.hasText(name, "name must not be empty");
            SsfEventFamily family = SsfEventFamily.named(name);
            if (family != null) {
                return maxAge(family, maxAge);
            }
            if (name.endsWith("/") || name.endsWith(":")) {
                return maxAgeOfNamespace(name, maxAge);
            }
            return maxAge(eventType(name), maxAge);
        }

        /**
         * A name that is no event type would be a limit for nothing, without anybody
         * noticing. And a configuration does not always keep the case of a name, an
         * environment variable for instance: an alias is found whatever its case is, if
         * only one alias is written that way.
         */
        private static String eventType(String name) {
            String resolved = SsfEventTypes.resolveName(name);
            if (resolved != null) {
                return resolved;
            }
            throw new IllegalArgumentException("'" + name + "' is no event type: not the URI of one, no alias, "
                    + "no family " + SsfEventFamily.names() + " and not what URIs start with, which ends in / or :");
        }

        /**
         * @param clock tells the time, for a test that lets it pass
         */
        public Builder clock(Clock clock) {
            SsfAssert.notNull(clock, "clock must not be null");
            this.clock = clock;
            return this;
        }

        public SsfSetMaxAgePolicy build() {
            return new SsfSetMaxAgePolicy(this);
        }

        private static Duration positive(Duration maxAge) {
            SsfAssert.isTrue(maxAge == null || (!maxAge.isNegative() && !maxAge.isZero()), "maxAge must be positive");
            return maxAge;
        }

    }

}
