package org.easyssf.transmitter.receiver;

import java.net.URI;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfProfile;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.stream.SsfStreamState;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.settings.SsfPushEndpointPatterns;

/**
 * What a transmitter knows of one of its receivers apart from its streams: who it is and
 * what it may have. A receiver need not be registered; one that is not gets what the
 * transmitter offers to everybody.
 *
 * <p>
 * A registration is the transmitter's, not the receiver's: the receiver cannot read or
 * change it through the stream management API, where it shows only in what a stream
 * configuration says the stream can deliver.
 */
public final class SsfReceiverRegistration {

    private final String name;

    private final String clientId;

    private final String description;

    private final List<String> audience;

    private final List<String> events;

    private final Set<SsfDeliveryMethod> deliveryMethods;

    private final SsfReceiverAccess access;

    private final List<String> pushEndpointPatterns;

    private final SsfProfile profile;

    private final Duration minVerificationInterval;

    private final Duration inactivityTimeout;

    private final SsfStreamState defaultStreamStatus;

    private final Boolean verifyStreamAfterCreation;

    private final Boolean verificationRegardlessOfStatus;

    private final Boolean tracePropagation;

    private final Map<String, Object> attributes;

    private SsfReceiverRegistration(Builder builder) {
        this.name = builder.name;
        this.clientId = builder.clientId;
        this.description = builder.description;
        this.audience = builder.audience;
        this.events = builder.events;
        this.deliveryMethods = builder.deliveryMethods;
        this.access = builder.access;
        this.pushEndpointPatterns = builder.pushEndpointPatterns;
        this.profile = builder.profile;
        this.minVerificationInterval = builder.minVerificationInterval;
        this.inactivityTimeout = builder.inactivityTimeout;
        this.defaultStreamStatus = builder.defaultStreamStatus;
        this.verifyStreamAfterCreation = builder.verifyStreamAfterCreation;
        this.verificationRegardlessOfStatus = builder.verificationRegardlessOfStatus;
        this.tracePropagation = builder.tracePropagation;
        this.attributes = SsfCollections.copyOf(builder.attributes);
    }

    /**
     * @param name the name of the receiver at its transmitter: what the
     * {@link org.easyssf.transmitter.auth.SsfReceiverAuthenticator} calls it, and what
     * its streams are kept under
     */
    public static Builder builder(String name) {
        SsfAssert.hasText(name, "name must not be empty");
        return new Builder(name);
    }

    public Builder toBuilder() {
        Builder builder = new Builder(this.name);
        builder.clientId = this.clientId;
        builder.description = this.description;
        builder.audience = this.audience;
        builder.events = this.events;
        builder.deliveryMethods = this.deliveryMethods;
        builder.access = this.access;
        builder.pushEndpointPatterns = this.pushEndpointPatterns;
        builder.profile = this.profile;
        builder.minVerificationInterval = this.minVerificationInterval;
        builder.inactivityTimeout = this.inactivityTimeout;
        builder.defaultStreamStatus = this.defaultStreamStatus;
        builder.verifyStreamAfterCreation = this.verifyStreamAfterCreation;
        builder.verificationRegardlessOfStatus = this.verificationRegardlessOfStatus;
        builder.tracePropagation = this.tracePropagation;
        builder.attributes = this.attributes;
        return builder;
    }

    public String name() {
        return this.name;
    }

    /**
     * @return the OAuth 2.0 client the receiver is, if it is known as one: the client its
     * access tokens are issued to
     */
    public Optional<String> clientId() {
        return Optional.ofNullable(this.clientId);
    }

    public Optional<String> description() {
        return Optional.ofNullable(this.description);
    }

    /**
     * @return the audiences of the SETs for the receiver, the {@code aud} of its streams;
     * empty for the ones the transmitter gives every receiver
     */
    public List<String> audience() {
        return this.audience;
    }

    /**
     * @return the event types the receiver may get, as URIs; empty if it may get all the
     * transmitter supports
     */
    public Optional<List<String>> events() {
        return Optional.ofNullable(this.events);
    }

    /**
     * @return the delivery methods the receiver may ask for; empty if it may ask for all
     * the transmitter offers
     */
    public Optional<Set<SsfDeliveryMethod>> deliveryMethods() {
        return Optional.ofNullable(this.deliveryMethods);
    }

    /**
     * @return the most the receiver may do, whatever its credentials allow
     */
    public SsfReceiverAccess access() {
        return this.access;
    }

    /**
     * @return where the transmitter may push the SETs of the receiver, see
     * {@link Builder#pushEndpointPatterns(Collection)}; empty if it may push wherever the
     * receiver says
     */
    public List<String> pushEndpointPatterns() {
        return this.pushEndpointPatterns;
    }

    /**
     * @return the version of the protocol the receiver speaks
     */
    public SsfProfile profile() {
        return this.profile;
    }

    /**
     * How long this receiver has to wait between two verification requests for a stream
     * ({@code min_verification_interval}, SSF 1.0, section 8.1.1), in place of what the
     * transmitter says for all receivers; {@link Duration#ZERO} for no limit.
     * @return the interval of this receiver, empty if the one of the transmitter holds
     */
    public Optional<Duration> minVerificationInterval() {
        return Optional.ofNullable(this.minVerificationInterval);
    }

    /**
     * After how long without activity of this receiver its stream is paused, disabled or
     * deleted ({@code inactivity_timeout}, SSF 1.0, section 8.1.1), in place of what the
     * transmitter says for all receivers; {@link Duration#ZERO} for never. What becomes
     * of the stream then is the transmitter's to say for all of them.
     * @return the timeout of this receiver, empty if the one of the transmitter holds
     */
    public Optional<Duration> inactivityTimeout() {
        return Optional.ofNullable(this.inactivityTimeout);
    }

    /**
     * The status a stream of this receiver has when it was created. A stream is enabled
     * then, so that it delivers from the start, unless this says otherwise: paused for a
     * receiver whose stream is looked at before it is delivered to, which keeps what is
     * published meanwhile, or disabled, which does not (SSF 1.0, section 8.1.2). The
     * application enables such a stream through its stream administration; the receiver
     * reads the status at the status endpoint and may change it as well.
     * @return the status for this receiver, empty for enabled
     */
    public Optional<SsfStreamState> defaultStreamStatus() {
        return Optional.ofNullable(this.defaultStreamStatus);
    }

    /**
     * Whether a stream of this receiver gets a verification event when it was created,
     * without the receiver asking for one (SSF 1.0, section 8.1.4), in place of what the
     * transmitter says for all receivers.
     * @return what holds for this receiver, empty if the setting of the transmitter does
     */
    public Optional<Boolean> verifyStreamAfterCreation() {
        return Optional.ofNullable(this.verifyStreamAfterCreation);
    }

    /**
     * Whether a stream of this receiver gets a verification event whatever its status,
     * paused or disabled included. It does not unless this says so: SSF 1.0, section
     * 8.1.2 has a paused or disabled stream transmit nothing and exempts no event, which
     * is how the conformance suite of the OpenID Foundation reads it. A paused stream
     * keeps the verification event for when it is enabled, and a disabled one gets none.
     *
     * <p>
     * With {@code true} a receiver that asks whether its stream delivers gets an answer
     * for a paused and a disabled stream too, going by section 8.1.4, which lets a
     * transmitter send a verification event at any time; Keycloak does so. It is
     * something a transmitter and a receiver agree on before the receiver creates its
     * stream, which is why it is said here and not for all receivers of a transmitter.
     * @return what was agreed with this receiver, empty for the letter of section 8.1.2
     */
    public Optional<Boolean> verificationRegardlessOfStatus() {
        return Optional.ofNullable(this.verificationRegardlessOfStatus);
    }

    /**
     * Whether the pushes to this receiver carry the trace context of the transmitter (W3C
     * Trace Context, {@code traceparent} and {@code tracestate}), so that what the
     * receiver does with a SET shows in the same trace as its publication. It tells the
     * receiver the identifiers of the traces of the transmitter, which is why it is said
     * for each receiver and nothing is sent unless it is: for a receiver of the same
     * organisation, usually.
     * @return what was agreed with this receiver, empty for a push without trace context
     */
    public Optional<Boolean> tracePropagation() {
        return Optional.ofNullable(this.tracePropagation);
    }

    /**
     * Whether the transmitter may push the SETs of this receiver to the URL: the
     * {@code endpoint_url} of a stream is chosen by the receiver (RFC 8935, section 2),
     * and a receiver whose credentials are in the wrong hands would have the events of
     * its stream sent anywhere, or the transmitter call whatever it can reach.
     * @param endpointUrl the push endpoint a stream asks for
     * @return whether it fits one of the patterns, or there are none
     */
    public boolean allowsPushEndpoint(URI endpointUrl) {
        SsfAssert.notNull(endpointUrl, "endpointUrl must not be null");
        if (this.pushEndpointPatterns.isEmpty()) {
            return true;
        }
        return SsfPushEndpointPatterns.matches(this.pushEndpointPatterns, endpointUrl);
    }

    /**
     * @return what the application keeps with the receiver: a tenant, a contact, a plan.
     * The transmitter does not look at it
     */
    public Map<String, Object> attributes() {
        return this.attributes;
    }

    /**
     * @param supported the event types the transmitter supports
     * @return the ones of them the streams of this receiver can deliver, in that order:
     * the {@code events_supported} of its stream configurations (SSF 1.0, section 8.1.1)
     */
    public List<String> eventsOutOf(List<String> supported) {
        return (this.events != null) ? supported.stream().filter(this.events::contains).toList() : supported;
    }

    /**
     * @param offered the delivery methods the transmitter offers
     * @return the ones of them this receiver may ask for
     */
    public Set<SsfDeliveryMethod> deliveryMethodsOutOf(Set<SsfDeliveryMethod> offered) {
        if (this.deliveryMethods == null) {
            return offered;
        }
        Set<SsfDeliveryMethod> methods = EnumSet.noneOf(SsfDeliveryMethod.class);
        offered.stream().filter(this.deliveryMethods::contains).forEach(methods::add);
        return Collections.unmodifiableSet(methods);
    }

    @Override
    public String toString() {
        return "SsfReceiverRegistration[name=" + this.name + ", clientId=" + this.clientId + ", access=" + this.access
                + ", events=" + ((this.events != null) ? this.events.size() : "all") + ", deliveryMethods="
                + ((this.deliveryMethods != null) ? this.deliveryMethods : "all") + ", pushEndpointPatterns="
                + this.pushEndpointPatterns + ", profile=" + this.profile + "]";
    }

    public static final class Builder {

        private final String name;

        private String clientId;

        private String description;

        private List<String> audience = List.of();

        private List<String> events;

        private Set<SsfDeliveryMethod> deliveryMethods;

        private SsfReceiverAccess access = SsfReceiverAccess.MANAGE;

        private List<String> pushEndpointPatterns = List.of();

        private SsfProfile profile = SsfProfile.SSF_1_0;

        private Duration minVerificationInterval;

        private Duration inactivityTimeout;

        private SsfStreamState defaultStreamStatus;

        private Boolean verifyStreamAfterCreation;

        private Boolean verificationRegardlessOfStatus;

        private Boolean tracePropagation;

        private Map<String, Object> attributes = Map.of();

        private Builder(String name) {
            this.name = name;
        }

        /**
         * @param clientId the OAuth 2.0 client the receiver is; {@code null} if it is
         * known in another way
         */
        public Builder clientId(String clientId) {
            this.clientId = (clientId != null && !clientId.isBlank()) ? clientId : null;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        /**
         * @param audience the audiences of the SETs for the receiver; empty for the ones
         * the transmitter gives every receiver
         */
        public Builder audience(Collection<String> audience) {
            SsfAssert.notNull(audience, "audience must not be null");
            this.audience = List.copyOf(audience);
            return this;
        }

        public Builder audience(String... audience) {
            return audience(List.of(audience));
        }

        /**
         * @param events the event types the receiver may get, as URIs or aliases;
         * {@code null} for all the transmitter supports, which is the default
         */
        public Builder events(Collection<String> events) {
            this.events = (events != null) ? events.stream().map(SsfEventTypes::resolve).distinct().toList() : null;
            return this;
        }

        public Builder events(String... events) {
            return events(List.of(events));
        }

        /**
         * @param deliveryMethods the delivery methods the receiver may ask for;
         * {@code null} for all the transmitter offers, which is the default
         */
        public Builder deliveryMethods(Collection<SsfDeliveryMethod> deliveryMethods) {
            if (deliveryMethods == null) {
                this.deliveryMethods = null;
                return this;
            }
            Set<SsfDeliveryMethod> methods = EnumSet.noneOf(SsfDeliveryMethod.class);
            methods.addAll(deliveryMethods);
            this.deliveryMethods = Collections.unmodifiableSet(methods);
            return this;
        }

        public Builder deliveryMethods(SsfDeliveryMethod... deliveryMethods) {
            return deliveryMethods(List.of(deliveryMethods));
        }

        /**
         * @param access the most the receiver may do, whatever its credentials allow;
         * everything by default
         */
        public Builder access(SsfReceiverAccess access) {
            SsfAssert.notNull(access, "access must not be null");
            this.access = access;
            return this;
        }

        /**
         * Says where the transmitter may push the SETs of the receiver. A pattern is a
         * URL with scheme, host and path, which the push endpoint of a stream has to be
         * exactly, or such a URL followed by {@code *}, which it has to begin with:
         * {@code https://receiver.example/ssf/push} or
         * {@code https://receiver.example/ssf/*}. Scheme, host and port always have to be
         * the ones of the pattern; there is no wildcard for a host. Whether the
         * transmitter pushes without TLS at all is not the receiver's to say: an
         * {@code http} pattern counts where the settings of the transmitter allow such
         * URLs.
         * @param pushEndpointPatterns the patterns; empty for no limit, which is the
         * default
         * @throws IllegalArgumentException if one of them is no such pattern
         */
        public Builder pushEndpointPatterns(Collection<String> pushEndpointPatterns) {
            SsfAssert.notNull(pushEndpointPatterns, "pushEndpointPatterns must not be null");
            SsfPushEndpointPatterns.validate(pushEndpointPatterns);
            this.pushEndpointPatterns = List.copyOf(pushEndpointPatterns);
            return this;
        }

        public Builder pushEndpointPatterns(String... pushEndpointPatterns) {
            return pushEndpointPatterns(List.of(pushEndpointPatterns));
        }

        /**
         * @param profile the version of the protocol the receiver speaks, SSF 1.0 by
         * default
         */
        public Builder profile(SsfProfile profile) {
            SsfAssert.notNull(profile, "profile must not be null");
            this.profile = profile;
            return this;
        }

        /**
         * @param verificationRegardlessOfStatus whether a stream of this receiver gets a
         * verification event also while it is paused or disabled; {@code null}, the
         * default, and {@code false} for not
         */
        public Builder verificationRegardlessOfStatus(Boolean verificationRegardlessOfStatus) {
            this.verificationRegardlessOfStatus = verificationRegardlessOfStatus;
            return this;
        }

        /**
         * @param tracePropagation whether the pushes to this receiver carry the trace
         * context of the transmitter; {@code null}, the default, and {@code false} for
         * not
         */
        public Builder tracePropagation(Boolean tracePropagation) {
            this.tracePropagation = tracePropagation;
            return this;
        }

        /**
         * @param inactivityTimeout after how long without activity of this receiver its
         * stream is paused, disabled or deleted, a second at least; {@link Duration#ZERO}
         * for never; {@code null}, the default, for the timeout of the transmitter
         */
        public Builder inactivityTimeout(Duration inactivityTimeout) {
            SsfAssert.isTrue(
                    inactivityTimeout == null || inactivityTimeout.isZero() || inactivityTimeout.toSeconds() > 0,
                    "inactivityTimeout must be a second at least, or zero for never");
            this.inactivityTimeout = inactivityTimeout;
            return this;
        }

        /**
         * @param defaultStreamStatus the status a stream of this receiver has when it was
         * created; {@code null}, the default, for enabled
         */
        public Builder defaultStreamStatus(SsfStreamState defaultStreamStatus) {
            this.defaultStreamStatus = defaultStreamStatus;
            return this;
        }

        /**
         * @param verifyStreamAfterCreation whether a stream of this receiver gets a
         * verification event when it was created; {@code null}, the default, for what the
         * transmitter does for all receivers
         */
        public Builder verifyStreamAfterCreation(Boolean verifyStreamAfterCreation) {
            this.verifyStreamAfterCreation = verifyStreamAfterCreation;
            return this;
        }

        /**
         * @param minVerificationInterval how long this receiver has to wait between two
         * verification requests for a stream, {@link Duration#ZERO} for no limit;
         * {@code null}, the default, for the interval of the transmitter
         */
        public Builder minVerificationInterval(Duration minVerificationInterval) {
            SsfAssert.isTrue(minVerificationInterval == null || !minVerificationInterval.isNegative(),
                    "minVerificationInterval must not be negative");
            this.minVerificationInterval = minVerificationInterval;
            return this;
        }

        /**
         * @param attributes what the application keeps with the receiver
         */
        public Builder attributes(Map<String, Object> attributes) {
            SsfAssert.notNull(attributes, "attributes must not be null");
            this.attributes = attributes;
            return this;
        }

        public SsfReceiverRegistration build() {
            return new SsfReceiverRegistration(this);
        }

    }

}
