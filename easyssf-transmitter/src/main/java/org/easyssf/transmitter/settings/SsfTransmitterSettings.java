package org.easyssf.transmitter.settings;

import java.net.URI;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfProfile;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;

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

    /**
     * The largest SET a transmitter makes unless its settings say otherwise, in bytes: 64
     * KB less one, which is what the {@code TEXT} column of the outbox holds on MySQL and
     * MariaDB, and well below what a receiver takes in a push.
     */
    public static final int DEFAULT_MAX_SET_SIZE = 65_535;

    private final String issuer;

    private final List<String> eventsSupported;

    private final Set<SsfDeliveryMethod> deliveryMethods;

    private final Set<SsfProfile> profiles;

    private final String defaultSubjects;

    private final boolean subjectManagementEnabled;

    private final List<String> authorizationSchemes;

    private final Function<String, List<String>> audience;

    private final int maxPollEvents;

    private final int maxSetSize;

    private final Duration minVerificationInterval;

    private final boolean verifyStreamAfterCreation;

    private final Duration verifyStreamAfterCreationDelay;

    private final boolean streamPerDeliveryMethod;

    private final Duration inactivityTimeout;

    private final InactivityAction inactivityAction;

    private final List<String> insecurePushEndpointPatterns;

    private SsfTransmitterSettings(Builder builder) {
        this.issuer = builder.issuer;
        this.eventsSupported = builder.eventsSupported;
        this.deliveryMethods = Collections.unmodifiableSet(EnumSet.copyOf(builder.deliveryMethods));
        this.profiles = Collections.unmodifiableSet(EnumSet.copyOf(builder.profiles));
        this.defaultSubjects = builder.defaultSubjects;
        this.subjectManagementEnabled = builder.subjectManagementEnabled;
        this.authorizationSchemes = builder.authorizationSchemes;
        this.audience = builder.audience;
        this.maxPollEvents = builder.maxPollEvents;
        this.maxSetSize = builder.maxSetSize;
        this.minVerificationInterval = builder.minVerificationInterval;
        this.verifyStreamAfterCreation = builder.verifyStreamAfterCreation;
        this.verifyStreamAfterCreationDelay = builder.verifyStreamAfterCreationDelay;
        this.streamPerDeliveryMethod = builder.streamPerDeliveryMethod;
        this.inactivityTimeout = builder.inactivityTimeout;
        this.inactivityAction = builder.inactivityAction;
        this.insecurePushEndpointPatterns = builder.insecurePushEndpointPatterns;
    }

    /**
     * @param issuer the issuer of the transmitter, an https URL without query and
     * fragment (SSF 1.0, section 7.1) and without user information; its endpoints are
     * below it
     */
    public static Builder builder(String issuer) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        URI uri = URI.create(issuer);
        SsfAssert.isTrue(
                uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme())
                        || ("http".equalsIgnoreCase(uri.getScheme()) && SsfUris.isLoopback(uri))),
                "issuer must be an https URL, or an http URL of a loopback address");
        SsfAssert.isTrue(uri.getQuery() == null && uri.getFragment() == null,
                "issuer must not have a query or fragment");
        // it is the iss of every SET and the address of the metadata: nothing to log in
        // with
        SsfAssert.isTrue(uri.getRawUserInfo() == null, "issuer must not have user information");
        return new Builder(issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer);
    }

    /**
     * @return a builder with these settings, to change some of them
     */
    public Builder toBuilder() {
        Builder builder = new Builder(this.issuer);
        builder.eventsSupported = this.eventsSupported;
        builder.deliveryMethods = this.deliveryMethods;
        builder.profiles = this.profiles;
        builder.defaultSubjects = this.defaultSubjects;
        builder.subjectManagementEnabled = this.subjectManagementEnabled;
        builder.authorizationSchemes = this.authorizationSchemes;
        builder.audience = this.audience;
        builder.maxPollEvents = this.maxPollEvents;
        builder.maxSetSize = this.maxSetSize;
        builder.minVerificationInterval = this.minVerificationInterval;
        builder.verifyStreamAfterCreation = this.verifyStreamAfterCreation;
        builder.verifyStreamAfterCreationDelay = this.verifyStreamAfterCreationDelay;
        builder.streamPerDeliveryMethod = this.streamPerDeliveryMethod;
        builder.inactivityTimeout = this.inactivityTimeout;
        builder.inactivityAction = this.inactivityAction;
        builder.insecurePushEndpointPatterns = this.insecurePushEndpointPatterns;
        return builder;
    }

    /**
     * The issuer of the transmitter, without a slash at its end.
     */
    public String issuer() {
        return this.issuer;
    }

    /**
     * Whether this is a transmitter on the machine of a developer: its issuer is an
     * {@code http} URL of a loopback address, which SSF 1.0, section 7.2 does not allow
     * and nothing but a receiver on the same machine reaches. Where it pushes without TLS
     * is said apart, see {@link #insecurePushEndpointPatterns()}.
     */
    public boolean isLocal() {
        return this.issuer.regionMatches(true, 0, "http:", 0, 5);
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
     * @return the versions of the protocol the transmitter speaks: SSF 1.0, and
     * {@link SsfProfile#SSE_CAEP} if it has receivers of the drafts before it
     */
    public Set<SsfProfile> profiles() {
        return this.profiles;
    }

    /**
     * Which subjects a stream gets events for when none were registered with it:
     * {@link #DEFAULT_SUBJECTS_ALL} or {@link #DEFAULT_SUBJECTS_NONE}.
     */
    public String defaultSubjects() {
        return this.defaultSubjects;
    }

    /**
     * Whether receivers add subjects to their streams and remove them: the Add Subject
     * and the Remove Subject Endpoint, which SSF 1.0, section 7.1 has as optional. A
     * transmitter that delivers the events of all subjects and has no use for the two
     * leaves them out: its metadata does not name them and they are not there (404).
     * Subjects that were registered before stay in effect, and the application still
     * manages them itself: with {@link #DEFAULT_SUBJECTS_NONE} it is the only one that
     * says whose events a stream gets.
     * @return {@code true} unless switched off
     */
    public boolean subjectManagementEnabled() {
        return this.subjectManagementEnabled;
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

    /**
     * How large a SET may be once it is signed, in bytes. An event that makes a larger
     * one is refused when it is published.
     */
    public int maxSetSize() {
        return this.maxSetSize;
    }

    /**
     * How long a receiver has to wait between two verification requests for a stream
     * ({@code min_verification_interval}, SSF 1.0, section 8.1.1). A request that comes
     * sooner is answered with 429. {@link Duration#ZERO} for no limit.
     */
    public Duration minVerificationInterval() {
        return this.minVerificationInterval;
    }

    /**
     * Whether a stream gets a verification event when it was created, without its
     * receiver asking for one and so without a {@code state} (SSF 1.0, section 8.1.4: a
     * transmitter may send a verification event at any time). Not by default. Some
     * receivers wait for that event before they take a stream as working and never ask
     * for one themselves, Apple Business Manager among them. The registration of a
     * receiver may say otherwise for that receiver. The event does not count for the
     * {@link #minVerificationInterval()}.
     */
    public boolean verifyStreamAfterCreation() {
        return this.verifyStreamAfterCreation;
    }

    /**
     * How long the verification event of a stream that was just created waits before it
     * is pushed, a second and a half by default: the receiver learns the identifier of
     * its stream from the answer to its request, and a verification event that arrives
     * before that answer is one for a stream it does not know. A polled stream has the
     * event from the start; its receiver polls when it has the answer. An event that is
     * published for the stream meanwhile is not held back and is pushed first.
     */
    public Duration verifyStreamAfterCreationDelay() {
        return this.verifyStreamAfterCreationDelay;
    }

    /**
     * The event types a stream gets whatever its status, because they are about the
     * stream itself: the stream updated event, which tells of the status (SSF 1.0,
     * section 8.1.5), and the verification event for a receiver whose registration says
     * so (see {@code SsfReceiverRegistration#verificationRegardlessOfStatus()}).
     * @param verificationRegardlessOfStatus whether the verification event is one of them
     * @return the event types
     */
    public static Set<String> statusIndependentEventTypes(boolean verificationRegardlessOfStatus) {
        return verificationRegardlessOfStatus
                ? Set.of(SsfEventTypes.SSF_STREAM_UPDATED, SsfEventTypes.SSF_STREAM_VERIFICATION)
                : Set.of(SsfEventTypes.SSF_STREAM_UPDATED);
    }

    /**
     * Whether a receiver may have a stream for each delivery method, one that is pushed
     * to and one it polls, rather than one stream. The two deliver different event types:
     * what has to arrive at once is pushed, the rest is fetched at the pace of the
     * receiver.
     */
    public boolean streamPerDeliveryMethod() {
        return this.streamPerDeliveryMethod;
    }

    /**
     * After how long without activity of its receiver a stream is paused, disabled or
     * deleted ({@code inactivity_timeout}, SSF 1.0, section 8.1.1), {@code null} for
     * never. Activity is a poll of the stream and any call of the stream management API
     * that names it.
     */
    public Duration inactivityTimeout() {
        return this.inactivityTimeout;
    }

    /**
     * What becomes of a stream whose receiver was not seen for the
     * {@link #inactivityTimeout()}.
     */
    public InactivityAction inactivityAction() {
        return this.inactivityAction;
    }

    /**
     * @return the patterns of the {@code http} URLs the transmitter pushes to, empty by
     * default: it pushes over https only
     */
    public List<String> insecurePushEndpointPatterns() {
        return this.insecurePushEndpointPatterns;
    }

    /**
     * Whether the transmitter pushes to a URL: to an https URL, and to an http URL only
     * if it fits one of the {@link #insecurePushEndpointPatterns()}. What a receiver may
     * name of these is its registration's to say.
     * @param endpointUrl the push endpoint a stream asks for
     */
    public boolean allowsPushEndpoint(URI endpointUrl) {
        SsfAssert.notNull(endpointUrl, "endpointUrl must not be null");
        if ("https".equalsIgnoreCase(endpointUrl.getScheme())) {
            return true;
        }
        return "http".equalsIgnoreCase(endpointUrl.getScheme())
                && SsfPushEndpointPatterns.matches(this.insecurePushEndpointPatterns, endpointUrl);
    }

    /**
     * What a transmitter does with a stream whose receiver went quiet. The specification
     * leaves the choice to the transmitter (SSF 1.0, section 8.1.1).
     */
    public enum InactivityAction {

        /**
         * The stream is paused: its events are kept, and delivered when the receiver
         * enables it again. The receiver is told with a stream updated event.
         */
        PAUSE,

        /**
         * The stream is disabled: what waits is dropped and nothing is kept for it. The
         * receiver is told with a stream updated event.
         */
        DISABLE,

        /**
         * The stream is deleted. The receiver is not told; there is no event for it.
         */
        DELETE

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

        private List<String> eventsSupported = SsfEventTypes.eventTypes();

        private Set<SsfDeliveryMethod> deliveryMethods = EnumSet.allOf(SsfDeliveryMethod.class);

        private Set<SsfProfile> profiles = EnumSet.of(SsfProfile.SSF_1_0);

        private String defaultSubjects = DEFAULT_SUBJECTS_ALL;

        private boolean subjectManagementEnabled = true;

        private List<String> authorizationSchemes = List.of("urn:ietf:rfc:6750");

        private Function<String, List<String>> audience = List::of;

        private int maxPollEvents = 100;

        private int maxSetSize = DEFAULT_MAX_SET_SIZE;

        private Duration minVerificationInterval = Duration.ofSeconds(60);

        private boolean verifyStreamAfterCreation;

        private Duration verifyStreamAfterCreationDelay = Duration.ofMillis(1500);

        private boolean streamPerDeliveryMethod;

        private Duration inactivityTimeout;

        private InactivityAction inactivityAction = InactivityAction.PAUSE;

        private List<String> insecurePushEndpointPatterns = List.of();

        private Builder(String issuer) {
            this.issuer = issuer;
        }

        /**
         * @param eventsSupported the event types the transmitter can send (alias or URI).
         * By default {@link SsfEventTypes#eventTypes()}: every CAEP, RISC and SCIM event
         * type easyssf has a constant for. An event type of the application, one with an
         * alias of {@link SsfEventTypes#registerAlias} included, is offered when it is
         * named here.
         */
        public Builder eventsSupported(Collection<String> eventsSupported) {
            SsfAssert.notEmpty(eventsSupported, "eventsSupported must not be empty");
            // an alias, a URI, or the name of an event family for all its event types
            this.eventsSupported = SsfEventTypes.resolveAll(eventsSupported);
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
         * @param profiles the versions of the protocol the transmitter speaks, SSF 1.0 by
         * default. With {@link SsfProfile#SSE_CAEP} it publishes the legacy metadata as
         * well, and the receivers that are registered with that profile get streams and
         * SETs of that shape
         */
        public Builder profiles(Collection<SsfProfile> profiles) {
            SsfAssert.notEmpty(profiles, "profiles must not be empty");
            this.profiles = EnumSet.copyOf(profiles);
            return this;
        }

        public Builder profiles(SsfProfile... profiles) {
            return profiles(List.of(profiles));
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
         * @param subjectManagementEnabled whether receivers add subjects to their streams
         * and remove them, see {@link SsfTransmitterSettings#subjectManagementEnabled()};
         * on by default. Off and with {@link #DEFAULT_SUBJECTS_NONE}, a stream gets the
         * events of the subjects the application registers for it itself, and none until
         * it does
         */
        public Builder subjectManagementEnabled(boolean subjectManagementEnabled) {
            this.subjectManagementEnabled = subjectManagementEnabled;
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

        /**
         * @param maxSetSize how large a SET may be once it is signed (JWS compact
         * serialization), in bytes; {@value SsfTransmitterSettings#DEFAULT_MAX_SET_SIZE}
         * by default. An event that makes a larger one is refused when it is published. A
         * larger value needs an outbox that holds it, {@code MEDIUMTEXT} on MySQL and
         * MariaDB, and receivers that take it.
         */
        public Builder maxSetSize(int maxSetSize) {
            SsfAssert.isTrue(maxSetSize > 0, "maxSetSize must be positive");
            this.maxSetSize = maxSetSize;
            return this;
        }

        /**
         * @param minVerificationInterval how long a receiver has to wait between two
         * verification requests for a stream, a minute by default; {@link Duration#ZERO}
         * for no limit
         */
        public Builder minVerificationInterval(Duration minVerificationInterval) {
            SsfAssert.isTrue(minVerificationInterval != null && !minVerificationInterval.isNegative(),
                    "minVerificationInterval must not be negative");
            this.minVerificationInterval = minVerificationInterval;
            return this;
        }

        /**
         * @param verifyStreamAfterCreation {@code true} to send a verification event
         * without a {@code state} to every stream that is created; not by default
         */
        public Builder verifyStreamAfterCreation(boolean verifyStreamAfterCreation) {
            this.verifyStreamAfterCreation = verifyStreamAfterCreation;
            return this;
        }

        /**
         * @param verifyStreamAfterCreationDelay how long that verification event waits
         * before it is pushed, a second and a half by default; {@link Duration#ZERO} to
         * push it at once
         */
        public Builder verifyStreamAfterCreationDelay(Duration verifyStreamAfterCreationDelay) {
            SsfAssert.isTrue(verifyStreamAfterCreationDelay != null && !verifyStreamAfterCreationDelay.isNegative(),
                    "verifyStreamAfterCreationDelay must not be negative");
            this.verifyStreamAfterCreationDelay = verifyStreamAfterCreationDelay;
            return this;
        }

        /**
         * @param streamPerDeliveryMethod {@code true} to let a receiver have a stream
         * that is pushed to and a stream it polls, with different event types; by default
         * a receiver has one stream (SSF 1.0, section 8.1.1.1: a transmitter may support
         * several)
         */
        public Builder streamPerDeliveryMethod(boolean streamPerDeliveryMethod) {
            this.streamPerDeliveryMethod = streamPerDeliveryMethod;
            return this;
        }

        /**
         * @param inactivityTimeout after how long without activity of its receiver a
         * stream is paused, disabled or deleted; {@code null}, the default, for never
         */
        public Builder inactivityTimeout(Duration inactivityTimeout) {
            SsfAssert.isTrue(inactivityTimeout == null || inactivityTimeout.toSeconds() > 0,
                    "inactivityTimeout must be a second at least");
            this.inactivityTimeout = inactivityTimeout;
            return this;
        }

        /**
         * @param inactivityAction what becomes of a stream whose receiver went quiet; it
         * is paused by default
         */
        public Builder inactivityAction(InactivityAction inactivityAction) {
            SsfAssert.notNull(inactivityAction, "inactivityAction must not be null");
            this.inactivityAction = inactivityAction;
            return this;
        }

        /**
         * Says to which URLs the transmitter pushes without TLS. By default to none: a
         * SET is pushed over https and nothing else (RFC 8935, section 5.1), also by a
         * transmitter on the machine of a developer. The patterns are for development,
         * where the receiver is another process without a certificate:
         * {@code http://localhost:9001/ssf/*} for one, {@code http://*} for any.
         * @param insecurePushEndpointPatterns patterns for {@code http} URLs, see
         * {@link SsfPushEndpointPatterns}; none by default
         * @throws IllegalArgumentException if one of them is no pattern for http URLs
         */
        public Builder insecurePushEndpointPatterns(Collection<String> insecurePushEndpointPatterns) {
            SsfPushEndpointPatterns.validate(insecurePushEndpointPatterns);
            for (String pattern : insecurePushEndpointPatterns) {
                SsfAssert.isTrue("http".equals(SsfPushEndpointPatterns.schemeOf(pattern)),
                        "A pattern for insecure push endpoints is one for http URLs: " + SsfUris.forMessage(pattern));
            }
            this.insecurePushEndpointPatterns = List.copyOf(insecurePushEndpointPatterns);
            return this;
        }

        public Builder insecurePushEndpointPatterns(String... insecurePushEndpointPatterns) {
            return insecurePushEndpointPatterns(List.of(insecurePushEndpointPatterns));
        }

        public SsfTransmitterSettings build() {
            return new SsfTransmitterSettings(this);
        }

    }

}
