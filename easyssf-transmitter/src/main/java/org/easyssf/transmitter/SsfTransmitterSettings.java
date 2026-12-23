package org.easyssf.transmitter;

import java.net.URI;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;

/**
 * What makes one transmitter differ from another: its issuer, the events it supports, the
 * delivery methods it offers, which subjects a stream gets by default, and the audience
 * of its SETs. An application with tenants has one of these per tenant, with whatever
 * keeps streams and delivers SETs shared between them. Immutable.
 *
 * <p>
 * Both what a transmitter publishes about itself (the metadata, SSF 1.0, section 7.1) and
 * how it behaves follow from these settings. Not to be confused with that metadata, which
 * SSF calls the transmitter configuration, nor with the configuration of a stream.
 */
public final class SsfTransmitterSettings {

    /**
     * A stream gets the events of all subjects ({@code default_subjects}, SSF 1.0,
     * section 7.1).
     */
    public static final String DEFAULT_SUBJECTS_ALL = "ALL";

    /**
     * A stream gets the events of the subjects that were registered with it.
     */
    public static final String DEFAULT_SUBJECTS_NONE = "NONE";

    private final String issuer;

    private final List<String> eventsSupported;

    private final Set<SsfDeliveryMethod> deliveryMethods;

    private final String defaultSubjects;

    private final List<String> authorizationSchemes;

    private final Function<String, List<String>> audience;

    private final int maxPollEvents;

    private SsfTransmitterSettings(Builder builder) {
        this.issuer = builder.issuer;
        this.eventsSupported = builder.eventsSupported;
        this.deliveryMethods = Collections.unmodifiableSet(EnumSet.copyOf(builder.deliveryMethods));
        this.defaultSubjects = builder.defaultSubjects;
        this.authorizationSchemes = builder.authorizationSchemes;
        this.audience = builder.audience;
        this.maxPollEvents = builder.maxPollEvents;
    }

    /**
     * @param issuer the issuer of the transmitter, an https URL without query and
     * fragment (SSF 1.0, section 7.1); its endpoints are below it
     */
    public static Builder builder(String issuer) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        URI uri = URI.create(issuer);
        SsfAssert.isTrue("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null,
                "issuer must be an https URL");
        SsfAssert.isTrue(uri.getQuery() == null && uri.getFragment() == null,
                "issuer must not have a query or fragment");
        return new Builder(issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer);
    }

    /**
     * @return a builder with these settings, to change some of them
     */
    public Builder toBuilder() {
        Builder builder = new Builder(this.issuer);
        builder.eventsSupported = this.eventsSupported;
        builder.deliveryMethods = this.deliveryMethods;
        builder.defaultSubjects = this.defaultSubjects;
        builder.authorizationSchemes = this.authorizationSchemes;
        builder.audience = this.audience;
        builder.maxPollEvents = this.maxPollEvents;
        return builder;
    }

    /**
     * The issuer of the transmitter, without a slash at its end.
     */
    public String issuer() {
        return this.issuer;
    }

    /**
     * The event types the transmitter can send, as URIs: the {@code events_supported} of
     * its streams.
     */
    public List<String> eventsSupported() {
        return this.eventsSupported;
    }

    /**
     * The delivery methods receivers may ask for.
     */
    public Set<SsfDeliveryMethod> deliveryMethods() {
        return this.deliveryMethods;
    }

    /**
     * Which subjects a stream gets events for when none were registered with it:
     * {@link #DEFAULT_SUBJECTS_ALL} or {@link #DEFAULT_SUBJECTS_NONE}.
     */
    public String defaultSubjects() {
        return this.defaultSubjects;
    }

    /**
     * Whether a stream gets the events of the subjects registered with it only.
     */
    public boolean deliversRegisteredSubjectsOnly() {
        return DEFAULT_SUBJECTS_NONE.equals(this.defaultSubjects);
    }

    /**
     * The {@code spec_urn}s of the {@code authorization_schemes} in the metadata (SSF
     * 1.0, section 7.1.1).
     */
    public List<String> authorizationSchemes() {
        return this.authorizationSchemes;
    }

    /**
     * @param receiver the name of a receiver
     * @return the audiences of the SETs for that receiver, the {@code aud} of its stream
     */
    public List<String> audience(String receiver) {
        return this.audience.apply(receiver);
    }

    /**
     * How many SETs a poll response holds at most.
     */
    public int maxPollEvents() {
        return this.maxPollEvents;
    }

    @Override
    public String toString() {
        return "SsfTransmitterSettings[issuer=" + this.issuer + ", eventsSupported=" + this.eventsSupported.size()
                + ", deliveryMethods=" + this.deliveryMethods + ", defaultSubjects=" + this.defaultSubjects + "]";
    }

    /**
     * Builds {@link SsfTransmitterSettings}.
     */
    public static final class Builder {

        private final String issuer;

        private List<String> eventsSupported = SsfEventTypes.aliases()
            .values()
            .stream()
            .filter((eventType) -> !eventType.equals(SsfEventTypes.SSF_STREAM_VERIFICATION)
                    && !eventType.equals(SsfEventTypes.SSF_STREAM_UPDATED))
            .distinct()
            .toList();

        private Set<SsfDeliveryMethod> deliveryMethods = EnumSet.allOf(SsfDeliveryMethod.class);

        private String defaultSubjects = DEFAULT_SUBJECTS_ALL;

        private List<String> authorizationSchemes = List.of("urn:ietf:rfc:6750");

        private Function<String, List<String>> audience = List::of;

        private int maxPollEvents = 100;

        private Builder(String issuer) {
            this.issuer = issuer;
        }

        /**
         * @param eventsSupported the event types the transmitter can send (alias or URI).
         * By default every CAEP, RISC and SCIM event type that {@link SsfEventTypes}
         * knows.
         */
        public Builder eventsSupported(Collection<String> eventsSupported) {
            SsfAssert.notEmpty(eventsSupported, "eventsSupported must not be empty");
            this.eventsSupported = eventsSupported.stream().map(SsfEventTypes::resolve).distinct().toList();
            return this;
        }

        /**
         * @param eventsSupported the event types the transmitter can send (alias or URI)
         */
        public Builder eventsSupported(String... eventsSupported) {
            return eventsSupported(List.of(eventsSupported));
        }

        /**
         * @param deliveryMethods the delivery methods receivers may ask for, both by
         * default. Without {@link SsfDeliveryMethod#POLL} a stream has to name its
         * delivery.
         */
        public Builder deliveryMethods(Collection<SsfDeliveryMethod> deliveryMethods) {
            SsfAssert.notEmpty(deliveryMethods, "deliveryMethods must not be empty");
            this.deliveryMethods = EnumSet.copyOf(deliveryMethods);
            return this;
        }

        /**
         * @param deliveryMethods the delivery methods receivers may ask for
         */
        public Builder deliveryMethods(SsfDeliveryMethod... deliveryMethods) {
            return deliveryMethods(List.of(deliveryMethods));
        }

        /**
         * @param defaultSubjects which subjects a stream gets events for when none were
         * registered with it: {@link #DEFAULT_SUBJECTS_ALL} (the default) or
         * {@link #DEFAULT_SUBJECTS_NONE}
         */
        public Builder defaultSubjects(String defaultSubjects) {
            SsfAssert.isTrue(
                    DEFAULT_SUBJECTS_ALL.equals(defaultSubjects) || DEFAULT_SUBJECTS_NONE.equals(defaultSubjects),
                    "defaultSubjects must be ALL or NONE");
            this.defaultSubjects = defaultSubjects;
            return this;
        }

        /**
         * @param authorizationSchemes the {@code spec_urn}s of the
         * {@code authorization_schemes} (SSF 1.0, section 7.1.1),
         * {@code urn:ietf:rfc:6750} by default. The CAEP Interoperability Profile 1.0
         * (section 2.3.7) asks for {@code urn:ietf:rfc:6749}.
         */
        public Builder authorizationSchemes(Collection<String> authorizationSchemes) {
            SsfAssert.notEmpty(authorizationSchemes, "authorizationSchemes must not be empty");
            this.authorizationSchemes = List.copyOf(authorizationSchemes);
            return this;
        }

        /**
         * @param authorizationSchemes the {@code spec_urn}s of the
         * {@code authorization_schemes}
         */
        public Builder authorizationSchemes(String... authorizationSchemes) {
            return authorizationSchemes(List.of(authorizationSchemes));
        }

        /**
         * @param audience gives the audiences of the SETs for a receiver, by its name:
         * the {@code aud} of its stream. By default the name of the receiver.
         */
        public Builder audience(Function<String, List<String>> audience) {
            SsfAssert.notNull(audience, "audience must not be null");
            this.audience = audience;
            return this;
        }

        /**
         * @param maxPollEvents how many SETs a poll response holds at most, 100 by
         * default
         */
        public Builder maxPollEvents(int maxPollEvents) {
            SsfAssert.isTrue(maxPollEvents > 0, "maxPollEvents must be positive");
            this.maxPollEvents = maxPollEvents;
            return this;
        }

        public SsfTransmitterSettings build() {
            return new SsfTransmitterSettings(this);
        }

    }

}
