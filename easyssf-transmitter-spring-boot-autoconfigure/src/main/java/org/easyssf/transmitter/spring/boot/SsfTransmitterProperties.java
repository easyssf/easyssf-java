package org.easyssf.transmitter.spring.boot;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfProfile;
import org.easyssf.core.jdbc.SsfJdbcDatabase;
import org.easyssf.core.stream.SsfStreamState;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.outbox.SsfOutboxBackoff;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxSettings;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.util.unit.DataSize;

/**
 * Configuration properties for the OpenID Shared Signals Framework (SSF) transmitter of
 * the application: one transmitter, the one with the {@link #getIssuer() issuer}. An
 * application with a transmitter for each of its tenants declares them as beans instead.
 */
@ConfigurationProperties("easyssf.transmitter")
public class SsfTransmitterProperties {

    /**
     * Whether the SSF transmitter is enabled.
     */
    private boolean enabled = true;

    /**
     * The issuer of the transmitter, an https URL without query and fragment: the 'iss'
     * of its SETs and the URL its endpoints are below, as the receivers reach them.
     * Without it the application has no transmitter of its own configuration.
     */
    private String issuer;

    /**
     * The event types the transmitter can deliver, as URIs or aliases such as
     * 'CaepSessionRevoked'. Defaults to all event types easyssf knows.
     */
    private List<String> eventsSupported = new ArrayList<>();

    /**
     * The delivery methods a receiver may ask for.
     */
    private Set<SsfDeliveryMethod> deliveryMethods = EnumSet.allOf(SsfDeliveryMethod.class);

    /**
     * The versions of the protocol the transmitter speaks. With 'sse-caep' it publishes
     * the legacy metadata at /.well-known/sse-configuration as well, and the receivers
     * with that profile get streams and SETs of the drafts before SSF 1.0, which Apple
     * Business Manager needs.
     */
    private Set<SsfProfile> profiles = EnumSet.of(SsfProfile.SSF_1_0);

    /**
     * Which subjects a new stream gets the events of: 'all' but the ones its receiver
     * removes, or 'none' but the ones its receiver adds (SSF 1.0, section 7.1).
     */
    private DefaultSubjects defaultSubjects = DefaultSubjects.ALL;

    /**
     * Whether receivers add subjects to their streams and remove them. Off, the
     * transmitter has no Add Subject and no Remove Subject Endpoint and its metadata
     * names none. With 'default-subjects' 'none' a stream then gets the events of the
     * subjects the application registers for it itself only.
     */
    private boolean subjectManagementEnabled = true;

    /**
     * Whether a 'uri' subject without a path that a receiver added or removed, such as
     * 'wimse://trust.example.com', stands for every 'uri' subject under it.
     */
    private boolean matchSubjectsByOrigin;

    /**
     * The 'spec_urn' values of the authorization schemes the transmitter publishes in its
     * metadata (SSF 1.0, section 7.1.1). Defaults to bearer tokens, RFC 6750.
     */
    private List<String> authorizationSchemes = new ArrayList<>(List.of("urn:ietf:rfc:6750"));

    /**
     * The most SETs one poll response carries.
     */
    private int maxPollEvents = 100;

    /**
     * How large a SET may be once it is signed. An event that makes a larger one is
     * refused when it is published. The default is what the outbox holds on MySQL and
     * MariaDB.
     */
    private DataSize maxSetSize = DataSize.ofBytes(SsfTransmitterSettings.DEFAULT_MAX_SET_SIZE);

    /**
     * How long a receiver has to wait between two verification requests for a stream; a
     * request that comes sooner is answered with 429. 0 for no limit.
     */
    private Duration minVerificationInterval = Duration.ofSeconds(60);

    /**
     * Whether a stream gets a verification event, without a state, when it was created.
     * Some receivers wait for it and never ask for one, Apple Business Manager among
     * them.
     */
    private boolean verifyStreamAfterCreation;

    /**
     * How long that verification event waits before it is pushed, so that the receiver
     * has the answer that tells it the stream.
     */
    private Duration verifyStreamAfterCreationDelay = Duration.ofMillis(1500);

    /**
     * Whether a receiver may have a stream that is pushed to and a stream it polls, with
     * different event types, rather than one stream.
     */
    private boolean streamPerDeliveryMethod = false;

    /**
     * After how long without activity of its receiver, a poll or a call of the stream
     * management API, a stream is paused, disabled or deleted. Not set: never.
     */
    private Duration inactivityTimeout;

    /**
     * What becomes of a stream whose receiver was not seen for the inactivity timeout:
     * 'pause', 'disable' or 'delete'.
     */
    private SsfTransmitterSettings.InactivityAction inactivityAction = SsfTransmitterSettings.InactivityAction.PAUSE;

    /**
     * Patterns of the http URLs the transmitter pushes SETs to. None by default: it
     * pushes over https only. For development: 'http://localhost:9001/ssf/*' for one
     * receiver, 'http://*' for any.
     */
    private List<String> insecurePushEndpointUrls = new ArrayList<>();

    /**
     * Whether the transmitter pushes to public addresses only: a push endpoint whose host
     * is, or leads to, a loopback, private or link-local address is refused, when a
     * stream is created and before every push. Off by default, as a transmitter may push
     * to receivers next to it.
     */
    private boolean publicPushEndpointsOnly;

    /**
     * The receivers that may call the transmitter, by name: with a fixed token each, or
     * as clients of the authorization server the application is. Without any, and without
     * an authorization server or an SsfReceiverAuthenticator bean, every request to the
     * stream management API is answered with 401.
     */
    private final Map<String, Receiver> receivers = new LinkedHashMap<>();

    private final Signing signing = new Signing();

    private final Endpoints endpoints = new Endpoints();

    private final Administration administration = new Administration();

    private final Jdbc jdbc = new Jdbc();

    private final Outbox outbox = new Outbox();

    private final Metrics metrics = new Metrics();

    private final Observations observations = new Observations();

    private final AuthorizationServer authorizationServer = new AuthorizationServer();

    private final Oauth2 oauth2 = new Oauth2();

    public boolean isEnabled() {
        return this.enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getIssuer() {
        return this.issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public List<String> getEventsSupported() {
        return this.eventsSupported;
    }

    public void setEventsSupported(List<String> eventsSupported) {
        this.eventsSupported = eventsSupported;
    }

    public Set<SsfDeliveryMethod> getDeliveryMethods() {
        return this.deliveryMethods;
    }

    public void setDeliveryMethods(Set<SsfDeliveryMethod> deliveryMethods) {
        this.deliveryMethods = deliveryMethods;
    }

    public Set<SsfProfile> getProfiles() {
        return this.profiles;
    }

    public void setProfiles(Set<SsfProfile> profiles) {
        this.profiles = profiles;
    }

    public DefaultSubjects getDefaultSubjects() {
        return this.defaultSubjects;
    }

    public void setDefaultSubjects(DefaultSubjects defaultSubjects) {
        this.defaultSubjects = defaultSubjects;
    }

    public boolean isSubjectManagementEnabled() {
        return this.subjectManagementEnabled;
    }

    public void setSubjectManagementEnabled(boolean subjectManagementEnabled) {
        this.subjectManagementEnabled = subjectManagementEnabled;
    }

    public boolean isMatchSubjectsByOrigin() {
        return this.matchSubjectsByOrigin;
    }

    public void setMatchSubjectsByOrigin(boolean matchSubjectsByOrigin) {
        this.matchSubjectsByOrigin = matchSubjectsByOrigin;
    }

    public List<String> getAuthorizationSchemes() {
        return this.authorizationSchemes;
    }

    public void setAuthorizationSchemes(List<String> authorizationSchemes) {
        this.authorizationSchemes = authorizationSchemes;
    }

    public Duration getMinVerificationInterval() {
        return this.minVerificationInterval;
    }

    public void setMinVerificationInterval(Duration minVerificationInterval) {
        this.minVerificationInterval = minVerificationInterval;
    }

    public boolean isVerifyStreamAfterCreation() {
        return this.verifyStreamAfterCreation;
    }

    public void setVerifyStreamAfterCreation(boolean verifyStreamAfterCreation) {
        this.verifyStreamAfterCreation = verifyStreamAfterCreation;
    }

    public Duration getVerifyStreamAfterCreationDelay() {
        return this.verifyStreamAfterCreationDelay;
    }

    public void setVerifyStreamAfterCreationDelay(Duration verifyStreamAfterCreationDelay) {
        this.verifyStreamAfterCreationDelay = verifyStreamAfterCreationDelay;
    }

    public Duration getInactivityTimeout() {
        return this.inactivityTimeout;
    }

    public void setInactivityTimeout(Duration inactivityTimeout) {
        this.inactivityTimeout = inactivityTimeout;
    }

    public boolean isPublicPushEndpointsOnly() {
        return this.publicPushEndpointsOnly;
    }

    public void setPublicPushEndpointsOnly(boolean publicPushEndpointsOnly) {
        this.publicPushEndpointsOnly = publicPushEndpointsOnly;
    }

    public List<String> getInsecurePushEndpointUrls() {
        return this.insecurePushEndpointUrls;
    }

    public void setInsecurePushEndpointUrls(List<String> insecurePushEndpointUrls) {
        this.insecurePushEndpointUrls = insecurePushEndpointUrls;
    }

    public SsfTransmitterSettings.InactivityAction getInactivityAction() {
        return this.inactivityAction;
    }

    public void setInactivityAction(SsfTransmitterSettings.InactivityAction inactivityAction) {
        this.inactivityAction = inactivityAction;
    }

    public boolean isStreamPerDeliveryMethod() {
        return this.streamPerDeliveryMethod;
    }

    public void setStreamPerDeliveryMethod(boolean streamPerDeliveryMethod) {
        this.streamPerDeliveryMethod = streamPerDeliveryMethod;
    }

    public int getMaxPollEvents() {
        return this.maxPollEvents;
    }

    public void setMaxPollEvents(int maxPollEvents) {
        this.maxPollEvents = maxPollEvents;
    }

    public DataSize getMaxSetSize() {
        return this.maxSetSize;
    }

    public void setMaxSetSize(DataSize maxSetSize) {
        this.maxSetSize = maxSetSize;
    }

    public Map<String, Receiver> getReceivers() {
        return this.receivers;
    }

    public Signing getSigning() {
        return this.signing;
    }

    public Endpoints getEndpoints() {
        return this.endpoints;
    }

    public Administration getAdministration() {
        return this.administration;
    }

    public Jdbc getJdbc() {
        return this.jdbc;
    }

    public Outbox getOutbox() {
        return this.outbox;
    }

    public Observations getObservations() {
        return this.observations;
    }

    public Metrics getMetrics() {
        return this.metrics;
    }

    public AuthorizationServer getAuthorizationServer() {
        return this.authorizationServer;
    }

    public Oauth2 getOauth2() {
        return this.oauth2;
    }

    /**
     * The value of {@code default_subjects} in the transmitter metadata.
     */
    public enum DefaultSubjects {

        /**
         * A stream gets the events of all subjects but the ones its receiver removed.
         */
        ALL(SsfTransmitterSettings.DEFAULT_SUBJECTS_ALL),

        /**
         * A stream gets the events of the subjects its receiver added.
         */
        NONE(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE);

        private final String value;

        DefaultSubjects(String value) {
            this.value = value;
        }

        public String value() {
            return this.value;
        }

    }

    /**
     * A receiver that may call the transmitter, known by a fixed token or, in an
     * application that is a Spring Authorization Server, as one of its clients.
     */
    public static class Receiver {

        /**
         * The bearer token the receiver authenticates with (RFC 6750). It is a secret:
         * keep it out of the sources. Without it the receiver is a client: of the
         * authorization server the application is, or of the one of 'issuer-uri' or
         * 'client-registration'.
         */
        private String accessToken;

        /**
         * The OAuth 2.0 client that is this receiver, which calls with an access token
         * issued to it. Defaults to the name of the receiver, if it has no access token.
         */
        private String clientId;

        /**
         * For a receiver that is a client of another authorization server: the issuer of
         * that authorization server, the 'iss' of the access tokens the receiver calls
         * with. Its keys are read from its metadata unless 'jwk-set-uri' is set.
         */
        private String issuerUri;

        /**
         * Where the keys of the authorization server of 'issuer-uri' are, if they are not
         * to be read from its metadata.
         */
        private String jwkSetUri;

        /**
         * For a client of another authorization server that is asked about every access
         * token (RFC 7662), which allows opaque tokens and refuses revoked ones. It holds
         * for all receivers of that 'issuer-uri'.
         */
        private final Introspection introspection = new Introspection();

        /**
         * The Spring Security client registration ('spring.security.oauth2.client.
         * registration.<id>') that is this receiver: stands for the 'issuer-uri' and the
         * 'jwk-set-uri' of its provider and for its 'client-id'.
         */
        private String clientRegistration;

        /**
         * The event types the receiver may get, as URIs or aliases, out of the ones the
         * transmitter supports. Defaults to all of them.
         */
        private List<String> events = new ArrayList<>();

        /**
         * The delivery methods the receiver may ask for, out of the ones the transmitter
         * offers. Defaults to all of them.
         */
        private Set<SsfDeliveryMethod> deliveryMethods = EnumSet.noneOf(SsfDeliveryMethod.class);

        /**
         * Where the transmitter may push the SETs of the receiver: URLs the push endpoint
         * of its stream has to be, or, with '*' at the end, has to begin with, e.g.
         * 'https://receiver.example/ssf/*'. Without any the transmitter pushes wherever
         * the receiver says.
         */
        private List<String> pushEndpointUrls = new ArrayList<>();

        /**
         * How long this receiver has to wait between two verification requests for a
         * stream, in place of 'min-verification-interval' of the transmitter; 0 for no
         * limit.
         */
        private Duration minVerificationInterval;

        /**
         * How long this receiver may stay away from its stream before the stream is
         * paused, disabled or deleted; 0 for as long as it likes. Defaults to the timeout
         * of the transmitter.
         */
        private Duration inactivityTimeout;

        /**
         * The status a stream of this receiver has when it was created: enabled, paused
         * or disabled. Enabled by default.
         */
        private SsfStreamState defaultStreamStatus;

        /**
         * Whether a stream of this receiver gets a verification event when it was
         * created. Defaults to what the transmitter does for all receivers.
         */
        private Boolean verifyStreamAfterCreation;

        /**
         * Whether a stream of this receiver gets a verification event also while it is
         * paused or disabled, which the two sides agree on beforehand. Not by default.
         */
        private Boolean verificationRegardlessOfStatus;

        /**
         * Whether the pushes to this receiver carry the trace context of the transmitter
         * ('traceparent'), so that the receiver continues the trace of the event. It
         * tells the receiver the trace identifiers of the transmitter. Not by default.
         */
        private Boolean tracePropagation;

        /**
         * The version of the protocol the receiver speaks: 'ssf-1-0', or 'sse-caep' for a
         * receiver of the drafts before it, which the transmitter has to speak as well
         * ('easyssf.transmitter.profiles').
         */
        private SsfProfile profile = SsfProfile.SSF_1_0;

        /**
         * The 'aud' of the SETs for the receiver. Defaults to its name.
         */
        private List<String> audience = new ArrayList<>();

        /**
         * What the receiver may do: 'manage' everything, or 'read' the configuration and
         * the status of its streams and poll them. For a client of the authorization
         * server this is the most its access tokens allow, whatever their scopes.
         */
        private SsfReceiverAccess access = SsfReceiverAccess.MANAGE;

        public String getAccessToken() {
            return this.accessToken;
        }

        public void setAccessToken(String accessToken) {
            this.accessToken = accessToken;
        }

        public String getClientId() {
            return this.clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getIssuerUri() {
            return this.issuerUri;
        }

        public void setIssuerUri(String issuerUri) {
            this.issuerUri = issuerUri;
        }

        public String getJwkSetUri() {
            return this.jwkSetUri;
        }

        public void setJwkSetUri(String jwkSetUri) {
            this.jwkSetUri = jwkSetUri;
        }

        public Introspection getIntrospection() {
            return this.introspection;
        }

        public String getClientRegistration() {
            return this.clientRegistration;
        }

        public void setClientRegistration(String clientRegistration) {
            this.clientRegistration = clientRegistration;
        }

        /**
         * @return whether the receiver is a client of another authorization server than
         * the one the application may be
         */
        public boolean isClientOfAnotherIssuer() {
            return hasText(this.issuerUri) || hasText(this.clientRegistration);
        }

        private static boolean hasText(String value) {
            return value != null && !value.isBlank();
        }

        public List<String> getEvents() {
            return this.events;
        }

        public void setEvents(List<String> events) {
            this.events = events;
        }

        public Set<SsfDeliveryMethod> getDeliveryMethods() {
            return this.deliveryMethods;
        }

        public void setDeliveryMethods(Set<SsfDeliveryMethod> deliveryMethods) {
            this.deliveryMethods = deliveryMethods;
        }

        public List<String> getPushEndpointUrls() {
            return this.pushEndpointUrls;
        }

        public void setPushEndpointUrls(List<String> pushEndpointUrls) {
            this.pushEndpointUrls = pushEndpointUrls;
        }

        public Duration getMinVerificationInterval() {
            return this.minVerificationInterval;
        }

        public void setMinVerificationInterval(Duration minVerificationInterval) {
            this.minVerificationInterval = minVerificationInterval;
        }

        public Duration getInactivityTimeout() {
            return this.inactivityTimeout;
        }

        public void setInactivityTimeout(Duration inactivityTimeout) {
            this.inactivityTimeout = inactivityTimeout;
        }

        public SsfStreamState getDefaultStreamStatus() {
            return this.defaultStreamStatus;
        }

        public void setDefaultStreamStatus(SsfStreamState defaultStreamStatus) {
            this.defaultStreamStatus = defaultStreamStatus;
        }

        public Boolean getVerifyStreamAfterCreation() {
            return this.verifyStreamAfterCreation;
        }

        public void setVerifyStreamAfterCreation(Boolean verifyStreamAfterCreation) {
            this.verifyStreamAfterCreation = verifyStreamAfterCreation;
        }

        public Boolean getTracePropagation() {
            return this.tracePropagation;
        }

        public void setTracePropagation(Boolean tracePropagation) {
            this.tracePropagation = tracePropagation;
        }

        public Boolean getVerificationRegardlessOfStatus() {
            return this.verificationRegardlessOfStatus;
        }

        public void setVerificationRegardlessOfStatus(Boolean verificationRegardlessOfStatus) {
            this.verificationRegardlessOfStatus = verificationRegardlessOfStatus;
        }

        public SsfProfile getProfile() {
            return this.profile;
        }

        public void setProfile(SsfProfile profile) {
            this.profile = profile;
        }

        /**
         * @return whether the receiver is a client of the authorization server and not
         * one with a fixed token
         */
        public boolean isClient() {
            return this.accessToken == null || this.accessToken.isBlank();
        }

        public List<String> getAudience() {
            return this.audience;
        }

        public void setAudience(List<String> audience) {
            this.audience = audience;
        }

        public SsfReceiverAccess getAccess() {
            return this.access;
        }

        public void setAccess(SsfReceiverAccess access) {
            this.access = access;
        }

    }

    /**
     * The key the transmitter signs its SETs with.
     */
    public static class Signing {

        /**
         * The private key as a JWK (RFC 7517) in a JSON file, RSA or EC, with its 'kid'
         * and, to sign with another algorithm than RS256 or the one of its curve, its
         * 'alg'. Without it a key is generated when the application starts: the receivers
         * read the new one from the JWK Set, and every instance of the application has
         * another.
         */
        private Resource jwkLocation;

        /**
         * The keys as a JWK Set (RFC 7517, section 5) in a JSON file, in place of
         * 'jwk-location': the first private key signs, and all keys are published. To
         * change the key, put the new one first and leave the one before in the set until
         * the SETs signed with it are delivered; all instances get the same file.
         */
        private Resource jwkSetLocation;

        public Resource getJwkLocation() {
            return this.jwkLocation;
        }

        public void setJwkLocation(Resource jwkLocation) {
            this.jwkLocation = jwkLocation;
        }

        public Resource getJwkSetLocation() {
            return this.jwkSetLocation;
        }

        public void setJwkSetLocation(Resource jwkSetLocation) {
            this.jwkSetLocation = jwkSetLocation;
        }

    }

    /**
     * An application that is a Spring Authorization Server as well: its clients are the
     * receivers of the transmitter.
     */
    public static class AuthorizationServer {

        /**
         * Whether the clients of the authorization server are receivers, authenticated by
         * an access token it issued, and the transmitter signs with its key unless
         * 'signing.jwk-location' names another.
         */
        private boolean enabled = true;

        /**
         * Whether only the clients that are receivers under
         * 'easyssf.transmitter.receivers' may call the transmitter. Otherwise every
         * client with an access token of one of the scopes is a receiver, with the
         * settings of a receiver of its name if there is one.
         */
        private boolean configuredClientsOnly = false;

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isConfiguredClientsOnly() {
            return this.configuredClientsOnly;
        }

        public void setConfiguredClientsOnly(boolean configuredClientsOnly) {
            this.configuredClientsOnly = configuredClientsOnly;
        }

    }

    /**
     * How the authorization server of a receiver is asked about its access tokens (OAuth
     * 2.0 Token Introspection, RFC 7662).
     */
    public static class Introspection {

        /**
         * The introspection endpoint of the authorization server. With it the access
         * tokens of that authorization server are not verified as JWTs but asked about.
         */
        private String uri;

        /**
         * The Spring Security client registration ('spring.security.oauth2.client.
         * registration.<id>') the transmitter is at that authorization server, in place
         * of 'client-id' and 'client-secret': the endpoint is called as that client, with
         * its 'client-authentication-method' (client_secret_basic, client_secret_post or
         * client_secret_jwt), and is read from the metadata of its provider if 'uri' is
         * not set.
         */
        private String clientRegistration;

        /**
         * The client the transmitter is at that authorization server, to call the
         * introspection endpoint; it authenticates with its secret in the 'Authorization'
         * header (client_secret_basic).
         */
        private String clientId;

        /**
         * The secret of that client. It is a secret: keep it out of the sources.
         */
        private String clientSecret;

        /**
         * Who the assertion of a client registration that authenticates with
         * 'client_secret_jwt' is for, its 'aud'. Defaults to the issuer of the
         * authorization server; one that expects the URL of its token endpoint or of its
         * introspection endpoint there gets that URL here.
         */
        private String clientAssertionAudience;

        public String getClientAssertionAudience() {
            return this.clientAssertionAudience;
        }

        public void setClientAssertionAudience(String clientAssertionAudience) {
            this.clientAssertionAudience = clientAssertionAudience;
        }

        public String getUri() {
            return this.uri;
        }

        public void setUri(String uri) {
            this.uri = uri;
        }

        public String getClientId() {
            return this.clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getClientSecret() {
            return this.clientSecret;
        }

        public String getClientRegistration() {
            return this.clientRegistration;
        }

        public void setClientRegistration(String clientRegistration) {
            this.clientRegistration = clientRegistration;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }

    }

    /**
     * What an access token has to be like that a receiver calls the transmitter with,
     * whichever authorization server issued it: the one the application is, or the one of
     * a receiver ('receivers.<name>.issuer-uri').
     */
    public static class Oauth2 {

        /**
         * The scope of an access token that allows everything: also to create, change and
         * delete streams and to ask for verification (CAEP Interoperability Profile 1.0,
         * section 2.7).
         */
        private String manageScope = "ssf.manage";

        /**
         * The scope of an access token that allows to read the configuration and the
         * status of streams, and to poll them.
         */
        private String readScope = "ssf.read";

        /**
         * Whether only a token of the client itself is accepted, issued with the client
         * credentials grant, and not one a user got for the client.
         */
        private boolean clientCredentialsOnly = true;

        /**
         * What the 'aud' of an access token of another authorization server has to name
         * one of. Defaults to the issuer of the transmitter: a token has to be for the
         * transmitter, not for any API of that authorization server.
         */
        private List<String> audiences = new ArrayList<>();

        /**
         * The claims the client of an access token of another authorization server is
         * read from, the first that is there.
         */
        private List<String> clientIdClaims = new ArrayList<>(List.of("client_id", "azp"));

        /**
         * How long the answer of an introspection endpoint for an active token is kept,
         * and at most until the token expires; 0 for asking with every request. A token
         * that was revoked is accepted for that long at most.
         */
        private Duration introspectionCacheDuration = Duration.ZERO;

        /**
         * Patterns of the http URLs of authorization servers the transmitter calls
         * without TLS, for their metadata, their keys (jwk-set-uri) and their
         * introspection endpoint; without them only https and this machine. For
         * development: 'http://keycloak:8080/*', or 'http://*' for any.
         */
        private List<String> insecureUrls = new ArrayList<>();

        /**
         * How an access token of another authorization server shows that the client got
         * it for itself: the value one of these claims has to have, by the name of the
         * claim, with '{client_id}' for the client and '{client_id:lowercase}' for it in
         * lower case. Defaults to 'sub' being the client; what is set takes the place of
         * that.
         */
        private Map<String, String> clientTokenClaims = new LinkedHashMap<>();

        public String getManageScope() {
            return this.manageScope;
        }

        public void setManageScope(String manageScope) {
            this.manageScope = manageScope;
        }

        public String getReadScope() {
            return this.readScope;
        }

        public void setReadScope(String readScope) {
            this.readScope = readScope;
        }

        public boolean isClientCredentialsOnly() {
            return this.clientCredentialsOnly;
        }

        public void setClientCredentialsOnly(boolean clientCredentialsOnly) {
            this.clientCredentialsOnly = clientCredentialsOnly;
        }

        public List<String> getAudiences() {
            return this.audiences;
        }

        public void setAudiences(List<String> audiences) {
            this.audiences = audiences;
        }

        public List<String> getClientIdClaims() {
            return this.clientIdClaims;
        }

        public void setClientIdClaims(List<String> clientIdClaims) {
            this.clientIdClaims = clientIdClaims;
        }

        public Map<String, String> getClientTokenClaims() {
            return this.clientTokenClaims;
        }

        public void setClientTokenClaims(Map<String, String> clientTokenClaims) {
            this.clientTokenClaims = clientTokenClaims;
        }

        public Duration getIntrospectionCacheDuration() {
            return this.introspectionCacheDuration;
        }

        public void setIntrospectionCacheDuration(Duration introspectionCacheDuration) {
            this.introspectionCacheDuration = introspectionCacheDuration;
        }

        public List<String> getInsecureUrls() {
            return this.insecureUrls;
        }

        public void setInsecureUrls(List<String> insecureUrls) {
            this.insecureUrls = insecureUrls;
        }

    }

    /**
     * Where the state of the transmitter is kept.
     */
    public static class Jdbc {

        /**
         * Whether streams, their subjects and undelivered SETs are kept in the database
         * if the application has a JdbcTemplate. Otherwise they are kept in memory.
         */
        private boolean enabled = true;

        /**
         * When to create the tables if they do not exist: 'embedded' for embedded
         * databases only, 'always' or 'never'.
         */
        private InitializeSchema initializeSchema = InitializeSchema.EMBEDDED;

        /**
         * Prefix of the names of the tables.
         */
        private String tablePrefix = "EASYSSF_";

        /**
         * The database to take the one of the application for, where it is compatible
         * with another and its JDBC driver reports a name of its own: 'postgresql',
         * 'mysql', 'mariadb', 'oracle', 'sqlserver' or 'h2'. The tables and statements
         * are the ones of that database. By default the one the driver names.
         */
        private SsfJdbcDatabase database;

        /**
         * Whether the receivers are kept in the database as well, so that receivers
         * registered while the application runs are known to all its instances. The
         * receivers of the configuration are written there on startup.
         */
        private boolean storeReceivers = false;

        public boolean isStoreReceivers() {
            return this.storeReceivers;
        }

        public void setStoreReceivers(boolean storeReceivers) {
            this.storeReceivers = storeReceivers;
        }

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public InitializeSchema getInitializeSchema() {
            return this.initializeSchema;
        }

        public void setInitializeSchema(InitializeSchema initializeSchema) {
            this.initializeSchema = initializeSchema;
        }

        public String getTablePrefix() {
            return this.tablePrefix;
        }

        public SsfJdbcDatabase getDatabase() {
            return this.database;
        }

        public void setDatabase(SsfJdbcDatabase database) {
            this.database = database;
        }

        public void setTablePrefix(String tablePrefix) {
            this.tablePrefix = tablePrefix;
        }

        /**
         * When the tables of the transmitter are created.
         */
        public enum InitializeSchema {

            /**
             * Only in an embedded database.
             */
            EMBEDDED,

            /**
             * Whenever they do not exist.
             */
            ALWAYS,

            /**
             * Never: they are created with the schema script.
             */
            NEVER

        }

    }

    /**
     * How SETs that are pushed are delivered from the outbox.
     */
    public static class Outbox {

        /**
         * How often the outbox is looked through for SETs that are due again. A SET is
         * pushed at once when it is published, whatever this says.
         */
        private Duration interval = Duration.ofSeconds(5);

        /**
         * How many SETs are taken from the outbox at a time.
         */
        private int batchSize = 100;

        /**
         * How often a SET is pushed before it is given up.
         */
        private int maxAttempts = SsfOutboxBackoff.DEFAULT.maxAttempts();

        /**
         * How long to wait after the first failed push of a SET, after the second, and so
         * on; the last one repeats.
         */
        private List<Duration> backoff = SsfOutboxBackoff.DEFAULT.delays();

        /**
         * How long an instance may hold the SETs it took before another instance takes
         * them; longer than the slowest push.
         */
        private Duration claimLease = Duration.ofMinutes(5);

        /**
         * How many SETs of one stream are taken before those of the next, so that one
         * stream cannot fill a batch; 0 for the oldest SETs whatever their stream.
         */
        private int perStreamBatchSize = 0;

        /**
         * To how many streams SETs are pushed at the same time.
         */
        private int deliveryConcurrency = 1;

        /**
         * How long a SET may wait before it is given up; longer than the backoff takes.
         */
        private Duration pendingMaxAge = Duration.ofDays(3);

        /**
         * How long a delivered SET is kept, so that it is not queued twice.
         */
        private Duration deliveredRetention = Duration.ofHours(1);

        /**
         * How long a SET that was given up is kept.
         */
        private Duration deadLetterRetention = Duration.ofDays(7);

        /**
         * Whether the instances of the application deliver at the same time, each to
         * streams of its own, rather than one after another under a lock. For an outbox
         * in a database and more SETs than one instance pushes.
         */
        private boolean parallel = false;

        private final Poll poll = new Poll();

        public Duration getInterval() {
            return this.interval;
        }

        public void setInterval(Duration interval) {
            this.interval = interval;
        }

        public int getBatchSize() {
            return this.batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public int getMaxAttempts() {
            return this.maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public List<Duration> getBackoff() {
            return this.backoff;
        }

        public void setBackoff(List<Duration> backoff) {
            this.backoff = backoff;
        }

        public Duration getClaimLease() {
            return this.claimLease;
        }

        public void setClaimLease(Duration claimLease) {
            this.claimLease = claimLease;
        }

        public int getPerStreamBatchSize() {
            return this.perStreamBatchSize;
        }

        public void setPerStreamBatchSize(int perStreamBatchSize) {
            this.perStreamBatchSize = perStreamBatchSize;
        }

        public int getDeliveryConcurrency() {
            return this.deliveryConcurrency;
        }

        public void setDeliveryConcurrency(int deliveryConcurrency) {
            this.deliveryConcurrency = deliveryConcurrency;
        }

        public Duration getPendingMaxAge() {
            return this.pendingMaxAge;
        }

        public void setPendingMaxAge(Duration pendingMaxAge) {
            this.pendingMaxAge = pendingMaxAge;
        }

        public Duration getDeliveredRetention() {
            return this.deliveredRetention;
        }

        public void setDeliveredRetention(Duration deliveredRetention) {
            this.deliveredRetention = deliveredRetention;
        }

        public Duration getDeadLetterRetention() {
            return this.deadLetterRetention;
        }

        public void setDeadLetterRetention(Duration deadLetterRetention) {
            this.deadLetterRetention = deadLetterRetention;
        }

        public boolean isParallel() {
            return this.parallel;
        }

        public void setParallel(boolean parallel) {
            this.parallel = parallel;
        }

        public Poll getPoll() {
            return this.poll;
        }

        /**
         * @return the settings of the drainer that pushes
         */
        public SsfOutboxSettings toPushSettings() {
            return SsfOutboxSettings.builder(SsfOutboxKinds.PUSH)
                .parallel(this.parallel)
                .interval(this.interval)
                .batchSize(this.batchSize)
                .backoff(new SsfOutboxBackoff(this.maxAttempts, this.backoff))
                .claimLease(this.claimLease)
                .perOwnerBatchSize(this.perStreamBatchSize)
                .deliveryConcurrency(this.deliveryConcurrency)
                .pendingMaxAge(this.pendingMaxAge)
                .deliveredRetention(this.deliveredRetention)
                .deadLetterRetention(this.deadLetterRetention)
                .build();
        }

        /**
         * @return the settings of the drainer that keeps the SETs that are fetched tidy
         */
        public SsfOutboxSettings toPollSettings() {
            return SsfOutboxSettings.builder(SsfOutboxKinds.POLL)
                .parallel(this.parallel)
                .interval(this.poll.getCleanupInterval())
                .batchSize(this.batchSize)
                .pendingMaxAge(this.poll.getPendingMaxAge())
                .deliveredRetention(this.poll.getDeliveredRetention())
                .deadLetterRetention(this.poll.getDeadLetterRetention())
                .build();
        }

        /**
         * The SETs that wait for their receiver to fetch them (poll delivery).
         */
        public static class Poll {

            /**
             * How long a SET may wait to be fetched before it is given up.
             */
            private Duration pendingMaxAge = Duration.ofDays(7);

            /**
             * How long an acknowledged SET is kept, so that it is not queued twice.
             */
            private Duration deliveredRetention = Duration.ofHours(1);

            /**
             * How long a SET that was given up or that the receiver reported an error for
             * is kept.
             */
            private Duration deadLetterRetention = Duration.ofDays(14);

            /**
             * How often SETs that waited too long are given up and settled ones removed.
             */
            private Duration cleanupInterval = Duration.ofMinutes(1);

            public Duration getPendingMaxAge() {
                return this.pendingMaxAge;
            }

            public void setPendingMaxAge(Duration pendingMaxAge) {
                this.pendingMaxAge = pendingMaxAge;
            }

            public Duration getDeliveredRetention() {
                return this.deliveredRetention;
            }

            public void setDeliveredRetention(Duration deliveredRetention) {
                this.deliveredRetention = deliveredRetention;
            }

            public Duration getDeadLetterRetention() {
                return this.deadLetterRetention;
            }

            public void setDeadLetterRetention(Duration deadLetterRetention) {
                this.deadLetterRetention = deadLetterRetention;
            }

            public Duration getCleanupInterval() {
                return this.cleanupInterval;
            }

            public void setCleanupInterval(Duration cleanupInterval) {
                this.cleanupInterval = cleanupInterval;
            }

        }

    }

    /**
     * Whether the transmitter is measured.
     */
    public static class Metrics {

        /**
         * Whether SETs, pushes, polls and the outbox are recorded with Micrometer, if the
         * application has a MeterRegistry.
         */
        private boolean enabled = true;

        /**
         * For how long the gauge of the outbox answers with what it read last, so that a
         * registry that is scraped often does not query the outbox every time.
         */
        private Duration outboxCountsMaxAge = Duration.ofSeconds(10);

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getOutboxCountsMaxAge() {
            return this.outboxCountsMaxAge;
        }

        public void setOutboxCountsMaxAge(Duration outboxCountsMaxAge) {
            this.outboxCountsMaxAge = outboxCountsMaxAge;
        }

    }

    /**
     * Whether the transmitter is traced.
     */
    public static class Observations {

        /**
         * Whether the publication of an event, the SETs queued for it and their pushes
         * are observed with Micrometer, if the application has an ObservationRegistry: a
         * tracer shows them as spans of one trace.
         */
        private boolean enabled = true;

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

    }

    /**
     * Who may operate the transmitter: look at its streams and its outbox, and change
     * them.
     */
    public static class Administration {

        /**
         * The authority of Spring Security that allows changing the streams and the
         * outbox of the transmitter, and looking at them: ROLE_SSF_ADMIN or
         * SCOPE_ssf.admin. Without it, and without an SsfTransmitterAuthorizer bean,
         * nothing is checked.
         */
        private String manageAuthority;

        /**
         * The authority that allows looking only. Needs manage-authority.
         */
        private String readAuthority;

        public String getManageAuthority() {
            return this.manageAuthority;
        }

        public void setManageAuthority(String manageAuthority) {
            this.manageAuthority = manageAuthority;
        }

        public String getReadAuthority() {
            return this.readAuthority;
        }

        public void setReadAuthority(String readAuthority) {
            this.readAuthority = readAuthority;
        }

    }

    /**
     * The HTTP endpoints of the transmitter: metadata, JWK Set, stream management and
     * poll delivery.
     */
    public static class Endpoints {

        /**
         * Whether the application serves the endpoints of the transmitter with Spring
         * MVC.
         */
        private boolean enabled = true;

        /**
         * The largest request body the endpoints read; a larger one is answered with 413.
         */
        private DataSize maxRequestSize = DataSize.ofKilobytes(256);

        private final Cors cors = new Cors();

        private final Security security = new Security();

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public DataSize getMaxRequestSize() {
            return this.maxRequestSize;
        }

        public void setMaxRequestSize(DataSize maxRequestSize) {
            this.maxRequestSize = maxRequestSize;
        }

        public Cors getCors() {
            return this.cors;
        }

        public Security getSecurity() {
            return this.security;
        }

    }

    /**
     * Cross-Origin Resource Sharing for the public documents of the transmitter.
     */
    public static class Cors {

        /**
         * Whether the metadata and the JWK Set may be read from a page of another origin.
         * The endpoints a receiver authenticates for never permit it.
         */
        private boolean enabled = true;

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

    }

    /**
     * Spring Security for the endpoints of the transmitter.
     */
    public static class Security {

        /**
         * Whether a security filter chain lets the requests of receivers through to the
         * endpoints of the transmitter, which authenticate them by themselves.
         */
        private boolean enabled = true;

        public boolean isEnabled() {
            return this.enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

    }

}
