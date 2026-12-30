package org.easyssf.receiver.spring.boot;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SubjectCompatibilityMode;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;

/**
 * The settings of one SSF transmitter. {@link SsfReceiverProperties} binds them at
 * {@code easyssf.receiver.*} for the default transmitter, and at
 * {@code easyssf.receiver.transmitters.<name>.*} for every other one.
 */
public class SsfTransmitterProperties {

    /**
     * Issuer of the SSF transmitter. Every inbound SET must carry this value as its 'iss'
     * claim.
     */
    private String transmitterIssuer;

    /**
     * Location of the transmitter's SSF configuration metadata. Derived from the
     * transmitter issuer when not set.
     */
    private URI transmitterMetadataUrl;

    /**
     * Location of the JWK Set used to verify SET signatures. Discovered from the
     * transmitter metadata ('jwks_uri') when not set.
     */
    private URI transmitterJwksUrl;

    /**
     * Whether the transmitter issuer and the endpoints it publishes may use plain 'http'
     * on hosts other than loopback addresses. For test setups only, SSF requires 'https'.
     */
    private boolean allowInsecureHttp;

    /**
     * Audience this receiver is known as at the transmitter. When set, every inbound SET
     * must contain it in its 'aud' claim.
     */
    private String expectedAudience;

    /**
     * Issuers the transmitter is responsible for besides its own: its events only take
     * effect on the sessions and access tokens of users of these issuers. To set when the
     * transmitter is not the identity provider that issues the tokens.
     */
    private List<String> subjectIssuers = new ArrayList<>();

    /**
     * How the transmitter delivers SETs: 'push' to the endpoint of this application or
     * 'poll' from an endpoint of the transmitter.
     */
    private SsfDeliveryMethod deliveryMethod = SsfDeliveryMethod.PUSH;

    /**
     * Access token to authenticate with at the stream management and poll endpoints of
     * the transmitter, for transmitters that hand out long-lived tokens.
     */
    private String transmitterAccessToken;

    private final Oauth2 oauth2 = new Oauth2();

    private final Stream stream = new Stream();

    private final Poll poll = new Poll();

    private final SetValidation setValidation = new SetValidation();

    private final Push push = new Push();

    public String getTransmitterIssuer() {
        return this.transmitterIssuer;
    }

    public void setTransmitterIssuer(String transmitterIssuer) {
        this.transmitterIssuer = transmitterIssuer;
    }

    public URI getTransmitterMetadataUrl() {
        return this.transmitterMetadataUrl;
    }

    public void setTransmitterMetadataUrl(URI transmitterMetadataUrl) {
        this.transmitterMetadataUrl = transmitterMetadataUrl;
    }

    public boolean isAllowInsecureHttp() {
        return this.allowInsecureHttp;
    }

    public void setAllowInsecureHttp(boolean allowInsecureHttp) {
        this.allowInsecureHttp = allowInsecureHttp;
    }

    public URI getTransmitterJwksUrl() {
        return this.transmitterJwksUrl;
    }

    public void setTransmitterJwksUrl(URI transmitterJwksUrl) {
        this.transmitterJwksUrl = transmitterJwksUrl;
    }

    public String getExpectedAudience() {
        return this.expectedAudience;
    }

    public void setExpectedAudience(String expectedAudience) {
        this.expectedAudience = expectedAudience;
    }

    public List<String> getSubjectIssuers() {
        return this.subjectIssuers;
    }

    public void setSubjectIssuers(List<String> subjectIssuers) {
        this.subjectIssuers = subjectIssuers;
    }

    public SsfDeliveryMethod getDeliveryMethod() {
        return this.deliveryMethod;
    }

    public void setDeliveryMethod(SsfDeliveryMethod deliveryMethod) {
        this.deliveryMethod = deliveryMethod;
    }

    public String getTransmitterAccessToken() {
        return this.transmitterAccessToken;
    }

    public void setTransmitterAccessToken(String transmitterAccessToken) {
        this.transmitterAccessToken = transmitterAccessToken;
    }

    public Oauth2 getOauth2() {
        return this.oauth2;
    }

    public Stream getStream() {
        return this.stream;
    }

    public Poll getPoll() {
        return this.poll;
    }

    public SetValidation getSetValidation() {
        return this.setValidation;
    }

    public Push getPush() {
        return this.push;
    }

    /**
     * OAuth2 client credentials to authenticate with at the stream management and poll
     * endpoints of the transmitter.
     */
    public static class Oauth2 {

        /**
         * Name of a client registration of Spring Security under
         * 'spring.security.oauth2.client.registration' whose token endpoint, client id
         * and client secret the receiver uses, for an application that logs users in as
         * the client it manages its stream as. What is set here besides wins. The scopes
         * are not taken over: those of the registration are for the login of users.
         */
        private String clientRegistration;

        /**
         * Token endpoint to obtain access tokens from with the client credentials grant.
         */
        private URI tokenUri;

        /**
         * Client id of this receiver. Optional with 'client-assertion', for an
         * authorization server that tells the client by the assertion.
         */
        private String clientId;

        /**
         * Client secret of this receiver. Not needed when it authenticates with its TLS
         * client certificate ('tls-client-auth') or a JWT ('private-key-jwt',
         * 'client-assertion').
         */
        private String clientSecret;

        /**
         * Scopes to request.
         */
        private List<String> scopes = new ArrayList<>();

        /**
         * How the client authenticates at the token endpoint: 'basic'
         * (client_secret_basic), 'post' (client_secret_post), 'private-key-jwt' with a
         * JWT signed with the key of 'private-key-jwt.private-key' (private_key_jwt),
         * 'client-assertion' with a JWT of the platform, read from
         * 'client-assertion.file' or provided by a SsfClientAssertionProvider bean, or
         * 'tls-client-auth' with the client certificate of the SSL bundle
         * 'easyssf.receiver.http.ssl.bundle' (tls_client_auth and
         * self_signed_tls_client_auth of RFC 8705).
         */
        private ClientAuthenticationMethod clientAuthenticationMethod = ClientAuthenticationMethod.BASIC;

        /**
         * How long before its expiry an access token is renewed; never more than a
         * quarter of the token's lifetime.
         */
        private Duration expirySafetyWindow = Duration.ofSeconds(30);

        /**
         * Form parameters to send with the token request in addition to the grant, for
         * extensions of the token endpoint.
         */
        private final Map<String, String> additionalParameters = new LinkedHashMap<>();

        private final PrivateKeyJwt privateKeyJwt = new PrivateKeyJwt();

        private final ClientAssertion clientAssertion = new ClientAssertion();

        public String getClientRegistration() {
            return this.clientRegistration;
        }

        public void setClientRegistration(String clientRegistration) {
            this.clientRegistration = clientRegistration;
        }

        public URI getTokenUri() {
            return this.tokenUri;
        }

        public void setTokenUri(URI tokenUri) {
            this.tokenUri = tokenUri;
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

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }

        public List<String> getScopes() {
            return this.scopes;
        }

        public void setScopes(List<String> scopes) {
            this.scopes = scopes;
        }

        public ClientAuthenticationMethod getClientAuthenticationMethod() {
            return this.clientAuthenticationMethod;
        }

        public void setClientAuthenticationMethod(ClientAuthenticationMethod clientAuthenticationMethod) {
            this.clientAuthenticationMethod = clientAuthenticationMethod;
        }

        public Duration getExpirySafetyWindow() {
            return this.expirySafetyWindow;
        }

        public void setExpirySafetyWindow(Duration expirySafetyWindow) {
            this.expirySafetyWindow = expirySafetyWindow;
        }

        public Map<String, String> getAdditionalParameters() {
            return this.additionalParameters;
        }

        public PrivateKeyJwt getPrivateKeyJwt() {
            return this.privateKeyJwt;
        }

        public ClientAssertion getClientAssertion() {
            return this.clientAssertion;
        }

        /**
         * The JWT of the platform the client authenticates with at the token endpoint,
         * with the client authentication method 'client-assertion'.
         */
        public static class ClientAssertion {

            /**
             * File that holds the JWT, such as the projected service account token of a
             * Kubernetes pod. It is read for every token request. When not set, the
             * SsfClientAssertionProvider bean of the application provides the JWT.
             */
            private Path file;

            public Path getFile() {
                return this.file;
            }

            public void setFile(Path file) {
                this.file = file;
            }

        }

        /**
         * The JWT the client authenticates with at the token endpoint, with the client
         * authentication method 'private-key-jwt'.
         */
        public static class PrivateKeyJwt {

            /**
             * Private key of this receiver to sign the JWT with, an RSA or EC key in PEM
             * format: its location ('file:/etc/ssf/receiver.key', 'classpath:...') or the
             * PEM content itself.
             */
            private String privateKey;

            /**
             * Password of the private key, if it is encrypted.
             */
            private String privateKeyPassword;

            /**
             * Key id ('kid') of the JWT, by which the authorization server picks the key
             * from the JWK Set of the client. None is sent when not set.
             */
            private String keyId;

            /**
             * Certificate of the private key, in PEM format: its location or the PEM
             * content itself. For an authorization server that finds the key of the
             * client by its certificate, Microsoft Entra ID for instance: the JWT names
             * the certificate with its SHA-256 thumbprint ('x5t#S256'). Of a certificate
             * chain the first certificate is taken. None is named when not set.
             */
            private String certificate;

            /**
             * JWS algorithm of the JWT. When not set: RS256 for an RSA key, ES256, ES384
             * or ES512 by the curve of an EC key.
             */
            private String algorithm;

            /**
             * Audience ('aud') of the JWT, for an authorization server that expects its
             * issuer there. The token endpoint when not set.
             */
            private String audience;

            public String getPrivateKey() {
                return this.privateKey;
            }

            public void setPrivateKey(String privateKey) {
                this.privateKey = privateKey;
            }

            public String getPrivateKeyPassword() {
                return this.privateKeyPassword;
            }

            public void setPrivateKeyPassword(String privateKeyPassword) {
                this.privateKeyPassword = privateKeyPassword;
            }

            public String getKeyId() {
                return this.keyId;
            }

            public void setKeyId(String keyId) {
                this.keyId = keyId;
            }

            public String getCertificate() {
                return this.certificate;
            }

            public void setCertificate(String certificate) {
                this.certificate = certificate;
            }

            public String getAlgorithm() {
                return this.algorithm;
            }

            public void setAlgorithm(String algorithm) {
                this.algorithm = algorithm;
            }

            public String getAudience() {
                return this.audience;
            }

            public void setAudience(String audience) {
                this.audience = audience;
            }

        }

        public enum ClientAuthenticationMethod {

            /**
             * {@code client_secret_basic}: the secret with HTTP basic authentication.
             */
            BASIC,

            /**
             * {@code client_secret_post}: the secret in the request body.
             */
            POST,

            /**
             * {@code private_key_jwt} (OpenID Connect Core 1.0, section 9; RFC 7523): a
             * JWT signed with the private key of the client.
             */
            PRIVATE_KEY_JWT,

            /**
             * A JWT the client is given instead of one it signs (RFC 7523, section 2.2),
             * such as the service account token of a Kubernetes pod: from a file or an
             * {@code SsfClientAssertionProvider}.
             */
            CLIENT_ASSERTION,

            /**
             * {@code tls_client_auth} or {@code self_signed_tls_client_auth} (RFC 8705,
             * section 2): the client certificate the HTTP client presents in the TLS
             * handshake, and {@code client_id} in the request body.
             */
            TLS_CLIENT_AUTH

        }

    }

    /**
     * The event stream of this receiver at the transmitter.
     */
    public static class Stream {

        /**
         * Who manages the stream: with 'transmitter' the stream is created at the
         * transmitter, with 'receiver' this application looks its stream up on startup
         * and creates or updates it if necessary.
         */
        private Management management = Management.TRANSMITTER;

        /**
         * Identifier of a stream that was created at the transmitter. When set, the
         * stream is looked up on startup to learn its audience and poll endpoint.
         */
        private String id;

        /**
         * Event types (alias or URI) requested for a stream managed by the receiver.
         */
        private List<String> eventsRequested = new ArrayList<>(List.of("CaepSessionRevoked", "CaepCredentialChange"));

        /**
         * Description of a stream managed by the receiver.
         */
        private String description;

        /**
         * Whether a stream managed by the receiver is deleted at the transmitter when the
         * application stops.
         */
        private boolean deleteOnShutdown = false;

        public Management getManagement() {
            return this.management;
        }

        public void setManagement(Management management) {
            this.management = management;
        }

        public String getId() {
            return this.id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public List<String> getEventsRequested() {
            return this.eventsRequested;
        }

        public void setEventsRequested(List<String> eventsRequested) {
            this.eventsRequested = eventsRequested;
        }

        public String getDescription() {
            return this.description;
        }

        public void setDescription(String description) {
            this.description = description;
        }

        public boolean isDeleteOnShutdown() {
            return this.deleteOnShutdown;
        }

        public void setDeleteOnShutdown(boolean deleteOnShutdown) {
            this.deleteOnShutdown = deleteOnShutdown;
        }

        public enum Management {

            TRANSMITTER, RECEIVER

        }

    }

    /**
     * POLL delivery (RFC 8936).
     */
    public static class Poll {

        /**
         * Poll endpoint of the transmitter. Taken from the stream configuration when not
         * set.
         */
        private URI endpointUrl;

        /**
         * Whether the transmitter is polled periodically. Otherwise the application polls
         * by calling SsfPoller.pollNow().
         */
        private boolean autoStartup = true;

        /**
         * Time between two polls.
         */
        private Duration interval = Duration.ofSeconds(30);

        /**
         * Time to wait before the first poll.
         */
        private Duration initialDelay = Duration.ofSeconds(1);

        /**
         * Maximum number of SETs to fetch with one request.
         */
        private int maxEvents = 100;

        /**
         * Whether to long poll (RFC 8936): the transmitter holds a request until SETs are
         * available, and the next request goes out as soon as a response was handled.
         * Otherwise the transmitter is asked to answer at once and polled every
         * 'interval'. Requires a transmitter that holds requests; one that answers at
         * once is polled every 'interval' nevertheless.
         */
        private boolean longPolling = false;

        /**
         * How long the transmitter holds a long poll request, part of the agreement with
         * it. The request waits that long plus a margin for the response.
         */
        private Duration longPollingHold = Duration.ofSeconds(30);

        /**
         * Whether a poll response with an empty body or without the 'sets' member counts
         * as a response without SETs. RFC 8936 requires an empty 'sets' object, so such
         * an answer fails the poll by default. For a transmitter that does not follow the
         * RFC there.
         */
        private boolean allowEmptyResponse = false;

        private final RateLimit rateLimit = new RateLimit();

        public URI getEndpointUrl() {
            return this.endpointUrl;
        }

        public void setEndpointUrl(URI endpointUrl) {
            this.endpointUrl = endpointUrl;
        }

        public boolean isAutoStartup() {
            return this.autoStartup;
        }

        public void setAutoStartup(boolean autoStartup) {
            this.autoStartup = autoStartup;
        }

        public Duration getInterval() {
            return this.interval;
        }

        public void setInterval(Duration interval) {
            this.interval = interval;
        }

        public Duration getInitialDelay() {
            return this.initialDelay;
        }

        public void setInitialDelay(Duration initialDelay) {
            this.initialDelay = initialDelay;
        }

        public int getMaxEvents() {
            return this.maxEvents;
        }

        public void setMaxEvents(int maxEvents) {
            this.maxEvents = maxEvents;
        }

        public boolean isLongPolling() {
            return this.longPolling;
        }

        public void setLongPolling(boolean longPolling) {
            this.longPolling = longPolling;
        }

        public boolean isAllowEmptyResponse() {
            return this.allowEmptyResponse;
        }

        public void setAllowEmptyResponse(boolean allowEmptyResponse) {
            this.allowEmptyResponse = allowEmptyResponse;
        }

        public Duration getLongPollingHold() {
            return this.longPollingHold;
        }

        public void setLongPollingHold(Duration longPollingHold) {
            this.longPollingHold = longPollingHold;
        }

        public RateLimit getRateLimit() {
            return this.rateLimit;
        }

        /**
         * How the poller reacts when the transmitter rate-limits the poll endpoint.
         */
        public static class RateLimit {

            /**
             * Pause after a '429 Too Many Requests' without a 'Retry-After' header. Not
             * set: poll again at the regular interval.
             */
            private Duration fallbackBackoff;

            /**
             * Longest pause a 'Retry-After' header or the fallback can cause.
             */
            private Duration maxBackoff = Duration.ofMinutes(5);

            public Duration getFallbackBackoff() {
                return this.fallbackBackoff;
            }

            public void setFallbackBackoff(Duration fallbackBackoff) {
                this.fallbackBackoff = fallbackBackoff;
            }

            public Duration getMaxBackoff() {
                return this.maxBackoff;
            }

            public void setMaxBackoff(Duration maxBackoff) {
                this.maxBackoff = maxBackoff;
            }

        }

    }

    public static class SetValidation {

        /**
         * JWS algorithms accepted for SET signatures. Defaults to RS256, RS384, RS512,
         * PS256, PS384, PS512, ES384 and ES512. The algorithms on 256-bit elliptic curves
         * (ES256, ES256K, EdDSA, Ed25519) are being deprecated and accepted only when
         * listed here, with a warning.
         */
        private List<String> acceptedAlgorithms = new ArrayList<>(NimbusSsfSetVerifier.DEFAULT_ACCEPTED_ALGORITHMS);

        /**
         * Minimum RSA key size in bits for SET signing keys. Use 0 to disable the check,
         * and 3072 where the transmitter signs with such a key.
         */
        private int minRsaKeySize = 2048;

        /**
         * Whether the SET must be explicitly typed with a 'typ' header of 'secevent+jwt'.
         */
        private boolean requireTypeHeader = true;

        /**
         * How strictly the subject of a SET is validated: 'strict-ssf-1-0' requires the
         * top-level 'sub_id' claim of SSF 1.0, 'legacy' accepts SETs of transmitters
         * following earlier drafts, which put the subject into the event payload.
         */
        private SubjectCompatibilityMode subjectCompatibility = SubjectCompatibilityMode.STRICT_SSF_1_0;

        /**
         * Tolerated clock skew when checking that a SET was not issued in the future.
         */
        private Duration clockSkew = Duration.ofSeconds(60);

        /**
         * How long ago a SET may have been issued ('iat'); any age if not set. Has to be
         * longer than the transmitter keeps trying to deliver a SET.
         */
        private Duration maxAge;

        /**
         * How long ago a SET with an event of a type or a family may have been issued, in
         * place of 'max-age': by the alias or URI of an event type, by 'caep', 'risc',
         * 'scim', 'ssf' or a name of 'easyssf.receiver.event-families' for all event
         * types of that family, or by what the URIs of the event types of an application
         * start with, ending in '/' or ':'.
         */
        private Map<String, Duration> eventMaxAge = new LinkedHashMap<>();

        /**
         * Accepts SETs whatever audience they carry when neither 'expected-audience' is
         * set nor a stream is registered or looked up ('stream.management', 'stream.id')
         * that tells the audience. Off by default: a receiver without a known audience
         * fails to start, because it would accept SETs the transmitter issued for other
         * receivers. Only for a transmitter that sends no 'aud'.
         */
        private boolean allowAnyAudience = false;

        public List<String> getAcceptedAlgorithms() {
            return this.acceptedAlgorithms;
        }

        public void setAcceptedAlgorithms(List<String> acceptedAlgorithms) {
            this.acceptedAlgorithms = acceptedAlgorithms;
        }

        public int getMinRsaKeySize() {
            return this.minRsaKeySize;
        }

        public void setMinRsaKeySize(int minRsaKeySize) {
            this.minRsaKeySize = minRsaKeySize;
        }

        public boolean isRequireTypeHeader() {
            return this.requireTypeHeader;
        }

        public void setRequireTypeHeader(boolean requireTypeHeader) {
            this.requireTypeHeader = requireTypeHeader;
        }

        public SubjectCompatibilityMode getSubjectCompatibility() {
            return this.subjectCompatibility;
        }

        public void setSubjectCompatibility(SubjectCompatibilityMode subjectCompatibility) {
            this.subjectCompatibility = subjectCompatibility;
        }

        public Duration getClockSkew() {
            return this.clockSkew;
        }

        public void setClockSkew(Duration clockSkew) {
            this.clockSkew = clockSkew;
        }

        public Duration getMaxAge() {
            return this.maxAge;
        }

        public void setMaxAge(Duration maxAge) {
            this.maxAge = maxAge;
        }

        public Map<String, Duration> getEventMaxAge() {
            return this.eventMaxAge;
        }

        public void setEventMaxAge(Map<String, Duration> eventMaxAge) {
            this.eventMaxAge = eventMaxAge;
        }

        public boolean isAllowAnyAudience() {
            return this.allowAnyAudience;
        }

        public void setAllowAnyAudience(boolean allowAnyAudience) {
            this.allowAnyAudience = allowAnyAudience;
        }

    }

    /**
     * PUSH delivery (RFC 8935) from this transmitter.
     */
    public static class Push {

        /**
         * Exact value the transmitter must send in the 'Authorization' header, for
         * example 'Bearer s3cr3t'. No header check is performed when not set.
         */
        private String expectedAuthHeader;

        /**
         * URL under which the transmitter reaches the push endpoint. Required for a
         * stream managed by the receiver.
         */
        private URI deliveryEndpointUrl;

        public String getExpectedAuthHeader() {
            return this.expectedAuthHeader;
        }

        public void setExpectedAuthHeader(String expectedAuthHeader) {
            this.expectedAuthHeader = expectedAuthHeader;
        }

        public URI getDeliveryEndpointUrl() {
            return this.deliveryEndpointUrl;
        }

        public void setDeliveryEndpointUrl(URI deliveryEndpointUrl) {
            this.deliveryEndpointUrl = deliveryEndpointUrl;
        }

    }

}
