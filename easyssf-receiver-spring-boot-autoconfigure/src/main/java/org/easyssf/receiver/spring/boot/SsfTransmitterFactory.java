package org.easyssf.receiver.spring.boot;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.receiver.metrics.SsfReceiverMetrics;
import org.easyssf.receiver.poll.SsfPollAckStore;
import org.easyssf.receiver.poll.SsfPoller;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetMaxAgePolicy;
import org.easyssf.receiver.set.SsfSetPolicy;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.receiver.stream.SsfReceiverStream;
import org.easyssf.receiver.stream.SsfStreamClient;
import org.easyssf.receiver.stream.SsfStreamRegistrar;
import org.easyssf.receiver.stream.SsfStreamVerification;
import org.easyssf.receiver.transmitter.ClientCredentialsSsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.FileSsfClientAssertionProvider;
import org.easyssf.receiver.transmitter.SsfClientAssertionProvider;
import org.easyssf.receiver.transmitter.SsfTransmitter;
import org.easyssf.receiver.transmitter.SsfTransmitterMetadataResolver;
import org.easyssf.receiver.transmitter.SsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;
import org.easyssf.receiver.transmitter.SsfTransmitterUriPolicy;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.ssl.NoSuchSslBundleException;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.ssl.pem.PemContent;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.util.StringUtils;

/**
 * Builds the parts of a transmitter from its {@link SsfTransmitterProperties}. The
 * auto-configuration uses it for the beans of the default transmitter and for the
 * transmitters configured by name.
 */
public final class SsfTransmitterFactory {

    private static final Log logger = LogFactory.getLog(SsfTransmitterFactory.class);

    private SsfTransmitterFactory() {
    }

    /**
     * @return the prefix of the properties of the transmitter, for messages
     */
    public static String prefix(String name) {
        return SsfTransmitter.DEFAULT_NAME.equals(name) ? "easyssf.receiver."
                : "easyssf.receiver.transmitters." + name + ".";
    }

    public static String issuer(String name, SsfTransmitterProperties properties) {
        String issuer = properties.getTransmitterIssuer();
        if (!StringUtils.hasText(issuer)) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "transmitter-issuer", issuer,
                    "The issuer of the SSF transmitter must be configured");
        }
        return issuer;
    }

    public static SsfTransmitterUriPolicy uriPolicy(SsfTransmitterProperties properties) {
        return properties.isAllowInsecureHttp() ? SsfTransmitterUriPolicy.INSECURE : SsfTransmitterUriPolicy.DEFAULT;
    }

    public static SsfTransmitterMetadataResolver metadataResolver(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient) {
        String issuer = issuer(name, properties);
        SsfTransmitterMetadataResolver resolver;
        try {
            resolver = new SsfTransmitterMetadataResolver(issuer, properties.getTransmitterMetadataUrl(), httpClient,
                    uriPolicy(properties));
        }
        catch (IllegalArgumentException ex) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "transmitter-issuer", issuer,
                    ex.getMessage());
        }
        logger.info("SSF transmitter " + describe(name, issuer) + ": metadata is resolved from "
                + resolver.getMetadataUris());
        if (properties.isAllowInsecureHttp()) {
            List<URI> insecure = Stream
                .concat(Stream.of(URI.create(issuer), properties.getTransmitterJwksUrl()),
                        resolver.getMetadataUris().stream())
                .filter(SsfTransmitterUriPolicy::isInsecure)
                .filter((uri) -> !SsfTransmitterUriPolicy.isLoopback(uri))
                .toList();
            logger.warn(prefix(name) + "allow-insecure-http is on, the SSF transmitter " + describe(name, issuer)
                    + " is used without TLS. For development only" + (insecure.isEmpty() ? "." : ": " + insecure));
        }
        return resolver;
    }

    /**
     * The verifier of the transmitter. The audience it requires is the configured
     * {@code expected-audience}; without one, the audience of the stream once it is
     * registered or looked up, and SETs are left unverified
     * ({@link SsfTransmitterUnavailableException}: pushed SETs are answered with 503,
     * polled ones left unacknowledged, so the transmitter delivers them again) until it
     * is; without a stream, any audience, which only
     * {@code set-validation.allow-any-audience} allows.
     * @throws InvalidConfigurationPropertyValueException if the audience of the SETs
     * cannot be known, or an algorithm or the JWK Set URL is not acceptable
     */
    public static NimbusSsfSetVerifier verifier(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient, SsfTransmitterMetadataResolver metadataResolver,
            SsfReceiverStream receiverStream) {
        SsfTransmitterProperties.SetValidation validation = properties.getSetValidation();
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(issuer(name, properties),
                jwkSetUri(name, properties, metadataResolver), httpClient);
        if (StringUtils.hasText(properties.getExpectedAudience())) {
            verifier.setExpectedAudience(properties.getExpectedAudience());
        }
        else if (registersStream(properties)) {
            verifier.setExpectedAudiences(streamAudience(name, properties, receiverStream));
        }
        else if (validation.isAllowAnyAudience()) {
            logger.warn(prefix(name) + "set-validation.allow-any-audience is on and " + prefix(name)
                    + "expected-audience is not set, SETs that the transmitter "
                    + describe(name, properties.getTransmitterIssuer()) + " issued for other receivers are accepted "
                    + "as well");
        }
        else {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "expected-audience", null,
                    "The audience of the SETs must be known: set " + prefix(name) + "expected-audience, or let the "
                            + "receiver look the stream up (" + prefix(name) + "stream.management=receiver or "
                            + prefix(name) + "stream.id), or set " + prefix(name)
                            + "set-validation.allow-any-audience=true to accept SETs the transmitter issued for other "
                            + "receivers as well");
        }
        try {
            verifier.setAcceptedAlgorithms(validation.getAcceptedAlgorithms());
        }
        catch (IllegalArgumentException ex) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "set-validation.accepted-algorithms",
                    validation.getAcceptedAlgorithms(), ex.getMessage());
        }
        verifier.setMinRsaKeySize(validation.getMinRsaKeySize());
        verifier.setRequireTypeHeader(validation.isRequireTypeHeader());
        verifier.setSubjectCompatibilityMode(validation.getSubjectCompatibility());
        verifier.setClockSkew(validation.getClockSkew());
        configuredMaxAge(name, validation).ifPresent(verifier::addPolicy);
        return verifier;
    }

    /**
     * How old the SETs of the transmitter may be, as the properties say it:
     * {@code set-validation.max-age} for all, and {@code set-validation.event-max-age} by
     * event type or family. The verifier {@link #verifier} makes has this policy; the
     * auto-configuration gives it to a verifier of the application, and moves it where a
     * customizer puts another verifier around the one that has it. It is told from an age
     * policy of the application by {@link #isConfiguredMaxAge(SsfSetPolicy)}.
     * @return the policy, empty if the properties say nothing of the age
     * @throws InvalidConfigurationPropertyValueException if an age is not positive or an
     * event is not known
     */
    public static Optional<SsfSetPolicy> configuredMaxAge(String name,
            SsfTransmitterProperties.SetValidation validation) {
        SsfSetMaxAgePolicy policy = maxAgePolicy(name, validation);
        return policy.isEmpty() ? Optional.empty() : Optional.of(new ConfiguredMaxAge(policy));
    }

    /**
     * Whether a policy is the one {@link #configuredMaxAge} made of the properties, and
     * not an age policy the application has for itself.
     */
    public static boolean isConfiguredMaxAge(SsfSetPolicy policy) {
        return policy instanceof ConfiguredMaxAge;
    }

    /**
     * The age policy of the properties, as a type of its own: the starter moves and
     * counts the policy it made, and leaves the ones of the application alone.
     */
    private record ConfiguredMaxAge(SsfSetMaxAgePolicy policy) implements SsfSetPolicy {

        @Override
        public void check(SsfEventToken eventToken) {
            this.policy.check(eventToken);
        }

    }

    private static SsfSetMaxAgePolicy maxAgePolicy(String name, SsfTransmitterProperties.SetValidation validation) {
        SsfSetMaxAgePolicy.Builder policy = SsfSetMaxAgePolicy.builder();
        try {
            policy.maxAge(validation.getMaxAge());
        }
        catch (IllegalArgumentException ex) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "set-validation.max-age",
                    validation.getMaxAge(), ex.getMessage());
        }
        validation.getEventMaxAge().forEach((event, maxAge) -> {
            try {
                policy.maxAgeOf(event, maxAge);
            }
            catch (IllegalArgumentException ex) {
                throw new InvalidConfigurationPropertyValueException(
                        prefix(name) + "set-validation.event-max-age." + event, maxAge, ex.getMessage());
            }
        });
        return policy.build();
    }

    /**
     * The SSL bundle for calls to the transmitter and to the token endpoint,
     * {@code easyssf.receiver.http.ssl.bundle}: the trust material and, for mutual TLS
     * (RFC 8705), the client certificate of the receiver.
     * @param http the {@code easyssf.receiver.http.*} properties
     * @param sslBundles the SSL bundles of the application, {@code null} if it has none
     * @return the bundle, {@code null} if none is configured
     */
    public static SslBundle sslBundle(SsfReceiverProperties.Http http, SslBundles sslBundles) {
        String bundle = (http != null) ? http.getSsl().getBundle() : null;
        if (!StringUtils.hasText(bundle)) {
            return null;
        }
        if (sslBundles != null) {
            try {
                return sslBundles.getBundle(bundle);
            }
            catch (NoSuchSslBundleException ex) {
                // reported below
            }
        }
        throw new InvalidConfigurationPropertyValueException("easyssf.receiver.http.ssl.bundle", bundle,
                "There is no SSL bundle of that name, configure it at spring.ssl.bundle.*");
    }

    public static SsfTransmitterTokenProvider tokenProvider(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient) {
        return tokenProvider(name, properties, httpClient, null);
    }

    /**
     * The token provider of a transmitter.
     * @param clientAssertionProvider provides the JWT for the client authentication
     * method {@code client-assertion} when no {@code oauth2.client-assertion.file} is
     * configured; {@code null} if there is none
     */
    public static SsfTransmitterTokenProvider tokenProvider(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient, SsfClientAssertionProvider clientAssertionProvider) {
        if (StringUtils.hasText(properties.getTransmitterAccessToken())) {
            String accessToken = properties.getTransmitterAccessToken();
            return () -> accessToken;
        }
        SsfTransmitterProperties.Oauth2 oauth2 = properties.getOauth2();
        if (oauth2.getTokenUri() == null && StringUtils.hasText(oauth2.getClientRegistration())) {
            // nothing read the registration: there is no OAuth 2.0 client of Spring
            // Security
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "oauth2.client-registration",
                    oauth2.getClientRegistration(),
                    "A client registration is read with spring-security-oauth2-client on the class path, as with "
                            + "spring-boot-starter-security-oauth2-client. Without it set oauth2.token-uri, "
                            + "oauth2.client-id and oauth2.client-secret");
        }
        if (oauth2.getTokenUri() == null) {
            return () -> null;
        }
        try {
            // the client secret or assertion goes there, RFC 6749, section 3.2: the token
            // endpoint is held to the policy of the endpoints the access token goes to
            uriPolicy(properties).checkEndpoint(oauth2.getTokenUri(), "The token endpoint");
        }
        catch (IllegalArgumentException ex) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "oauth2.token-uri",
                    oauth2.getTokenUri(), ex.getMessage());
        }
        SsfTransmitterProperties.Oauth2.ClientAuthenticationMethod method = oauth2.getClientAuthenticationMethod();
        // RFC 8705, section 2: the certificate of the HTTP client authenticates; RFC
        // 7523, section 2.2: a JWT does, which may tell the client as well. No secret
        // in either case.
        boolean assertion = method == SsfTransmitterProperties.Oauth2.ClientAuthenticationMethod.CLIENT_ASSERTION;
        boolean secret = !assertion
                && method != SsfTransmitterProperties.Oauth2.ClientAuthenticationMethod.TLS_CLIENT_AUTH
                && method != SsfTransmitterProperties.Oauth2.ClientAuthenticationMethod.PRIVATE_KEY_JWT;
        if ((!assertion && !StringUtils.hasText(oauth2.getClientId()))
                || (secret && !StringUtils.hasText(oauth2.getClientSecret()))) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "oauth2.client-id",
                    oauth2.getClientId(),
                    prefix(name) + "oauth2.client-id and " + prefix(name)
                            + "oauth2.client-secret are required to obtain access tokens from " + prefix(name)
                            + "oauth2.token-uri (no secret with " + prefix(name)
                            + "oauth2.client-authentication-method=tls-client-auth, private-key-jwt or client-assertion)");
        }
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = switch (method) {
            case TLS_CLIENT_AUTH -> ClientCredentialsSsfTransmitterTokenProvider.withTlsClientAuthentication(httpClient,
                    oauth2.getTokenUri(), oauth2.getClientId());
            case PRIVATE_KEY_JWT -> privateKeyJwtTokenProvider(name, oauth2, httpClient);
            case CLIENT_ASSERTION ->
                ClientCredentialsSsfTransmitterTokenProvider.withClientAssertion(httpClient, oauth2.getTokenUri(),
                        oauth2.getClientId(), clientAssertionProvider(name, oauth2, clientAssertionProvider));
            default -> new ClientCredentialsSsfTransmitterTokenProvider(httpClient, oauth2.getTokenUri(),
                    oauth2.getClientId(), oauth2.getClientSecret());
        };
        tokenProvider.setScopes(oauth2.getScopes());
        tokenProvider
            .setAuthenticateWithRequestBody(method == SsfTransmitterProperties.Oauth2.ClientAuthenticationMethod.POST);
        tokenProvider.setExpirySafetyWindow(oauth2.getExpirySafetyWindow());
        tokenProvider.setAdditionalParameters(oauth2.getAdditionalParameters());
        return tokenProvider;
    }

    private static SsfClientAssertionProvider clientAssertionProvider(String name,
            SsfTransmitterProperties.Oauth2 oauth2, SsfClientAssertionProvider clientAssertionProvider) {
        if (oauth2.getClientAssertion().getFile() != null) {
            // the file may appear later, it is read with every token request
            return new FileSsfClientAssertionProvider(oauth2.getClientAssertion().getFile());
        }
        if (clientAssertionProvider == null) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "oauth2.client-assertion.file", null,
                    "The file with the client assertion or a SsfClientAssertionProvider bean is required for "
                            + prefix(name) + "oauth2.client-authentication-method=client-assertion");
        }
        return clientAssertionProvider;
    }

    private static ClientCredentialsSsfTransmitterTokenProvider privateKeyJwtTokenProvider(String name,
            SsfTransmitterProperties.Oauth2 oauth2, SsfHttpClient httpClient) {
        SsfTransmitterProperties.Oauth2.PrivateKeyJwt jwt = oauth2.getPrivateKeyJwt();
        String property = prefix(name) + "oauth2.private-key-jwt.";
        if (!StringUtils.hasText(jwt.getPrivateKey())) {
            throw new InvalidConfigurationPropertyValueException(property + "private-key", null,
                    "The private key to sign the client assertion with is required for " + prefix(name)
                            + "oauth2.client-authentication-method=private-key-jwt");
        }
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider;
        try {
            // a location or the PEM content itself, like the PEM SSL bundles
            String pem = PemContent.isPresentInText(jwt.getPrivateKey()) ? jwt.getPrivateKey()
                    : new DefaultResourceLoader().getResource(jwt.getPrivateKey())
                        .getContentAsString(StandardCharsets.UTF_8);
            PrivateKey privateKey = PemContent.of(pem).getPrivateKey(jwt.getPrivateKeyPassword());
            if (privateKey == null) {
                throw new IllegalArgumentException("It holds no private key");
            }
            tokenProvider = ClientCredentialsSsfTransmitterTokenProvider.withPrivateKeyJwt(httpClient,
                    oauth2.getTokenUri(), oauth2.getClientId(), privateKey, jwt.getKeyId());
        }
        catch (IOException | RuntimeException ex) {
            // never the value: it may be the key itself
            throw new InvalidConfigurationPropertyValueException(property + "private-key", null,
                    "The private key could not be read: " + ex.getMessage());
        }
        if (StringUtils.hasText(jwt.getAlgorithm())) {
            try {
                tokenProvider.setClientAssertionAlgorithm(jwt.getAlgorithm());
            }
            catch (IllegalArgumentException ex) {
                throw new InvalidConfigurationPropertyValueException(property + "algorithm", jwt.getAlgorithm(),
                        ex.getMessage());
            }
        }
        if (StringUtils.hasText(jwt.getCertificate())) {
            // after the algorithm, with which the certificate is checked against the key
            try {
                String pem = PemContent.isPresentInText(jwt.getCertificate()) ? jwt.getCertificate()
                        : new DefaultResourceLoader().getResource(jwt.getCertificate())
                            .getContentAsString(StandardCharsets.UTF_8);
                List<X509Certificate> certificates = PemContent.of(pem).getCertificates();
                if (certificates.isEmpty()) {
                    throw new IllegalArgumentException("It holds no certificate");
                }
                tokenProvider.setClientAssertionCertificate(certificates.get(0));
            }
            catch (IOException | RuntimeException ex) {
                throw new InvalidConfigurationPropertyValueException(property + "certificate", null,
                        "The certificate could not be used: " + ex.getMessage());
            }
        }
        tokenProvider.setClientAssertionAudience(jwt.getAudience());
        return tokenProvider;
    }

    public static SsfStreamClient streamClient(SsfHttpClient httpClient, SsfTransmitterTokenProvider tokenProvider,
            SsfTransmitterMetadataResolver metadataResolver) {
        return new SsfStreamClient(httpClient, tokenProvider, metadataResolver);
    }

    public static SsfStreamVerification streamVerification(SsfReceiverStream receiverStream) {
        SsfStreamVerification verification = new SsfStreamVerification();
        verification.setStreamId(receiverStream::getStreamId);
        return verification;
    }

    /**
     * @return the registrar, {@code null} if the stream is neither looked up nor managed
     */
    public static SsfStreamRegistrar streamRegistrar(String name, SsfTransmitterProperties properties,
            SsfStreamClient streamClient, SsfReceiverStream receiverStream) {
        if (!registersStream(properties)) {
            return null;
        }
        SsfTransmitterProperties.Stream stream = properties.getStream();
        if (stream.getManagement() != SsfTransmitterProperties.Stream.Management.RECEIVER) {
            return SsfStreamRegistrar.forExistingStream(streamClient, receiverStream, stream.getId());
        }
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(streamClient, receiverStream,
                desiredStream(name, properties));
        registrar.setDeleteOnShutdown(stream.isDeleteOnShutdown());
        return registrar;
    }

    /**
     * @return the poller, {@code null} with PUSH delivery
     */
    public static SsfPoller poller(String name, SsfTransmitterProperties properties, SsfHttpClient httpClient,
            SsfTransmitterTokenProvider tokenProvider, SsfSetProcessor processor, SsfReceiverStream receiverStream,
            SsfReceiverMetrics metrics) {
        return poller(name, properties, httpClient, tokenProvider, processor, receiverStream, metrics, null);
    }

    /**
     * The HTTP client the poller of a transmitter calls the transmitter with: the given
     * client, unless long polling is on and the client is not a {@link JdkSsfHttpClient}.
     * A long poll waits longer than the read timeout of the application's
     * {@code RestClient} allows, and the {@code RestClient} has no timeout per request,
     * so the poller then gets a JDK client of its own, with the connect timeout and user
     * agent of the {@code http} properties and a read timeout that covers the hold time.
     * The auto-configuration uses it; an application that builds its own poller bean
     * passes whatever client it wants to {@link #poller}.
     * @param httpClient the client of the application
     * @param http the {@code easyssf.receiver.http.*} properties, {@code null} for their
     * defaults
     */
    public static SsfHttpClient pollHttpClient(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient, SsfReceiverProperties.Http http) {
        return pollHttpClient(name, properties, httpClient, http, null);
    }

    /**
     * The HTTP client the poller of a transmitter calls the transmitter with, see
     * {@link #pollHttpClient(String, SsfTransmitterProperties, SsfHttpClient, SsfReceiverProperties.Http)}.
     * @param httpClient the client of the application
     * @param http the {@code easyssf.receiver.http.*} properties, {@code null} for their
     * defaults
     * @param sslBundle the {@link #sslBundle SSL bundle} of the {@code http} properties
     * for a JDK client of the poller's own, {@code null} for the default of the JDK. A
     * poller that left the client certificate of the receiver behind could not use an
     * access token bound to it (RFC 8705, section 3).
     */
    public static SsfHttpClient pollHttpClient(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient, SsfReceiverProperties.Http http, SslBundle sslBundle) {
        SsfTransmitterProperties.Poll poll = properties.getPoll();
        if (properties.getDeliveryMethod() != SsfDeliveryMethod.POLL || !poll.isLongPolling()
                || httpClient instanceof JdkSsfHttpClient) {
            return httpClient;
        }
        Duration connectTimeout = (http != null && http.getConnectTimeout() != null) ? http.getConnectTimeout()
                : SsfReceiverProperties.Http.DEFAULT_TIMEOUT;
        JdkSsfHttpClient pollClient = new JdkSsfHttpClient(connectTimeout, poll.getLongPollingHold().plusSeconds(15),
                (sslBundle != null) ? sslBundle.createSslContext() : null);
        if (http != null) {
            pollClient.setUserAgent(http.getUserAgent());
            pollClient.setMaxResponseSize(http.getMaxResponseSize().toBytes());
        }
        logger.info(prefix(name) + "poll.long-polling is on, the poller calls the transmitter with the JDK HTTP "
                + "client rather than the RestClient of the application");
        return pollClient;
    }

    /**
     * @param httpClient the client the poller calls the transmitter with, see
     * {@link #pollHttpClient} for the one the auto-configuration chooses
     * @param ackStore keeps the acknowledgements the poller owes the transmitter,
     * {@code null} for the in-memory default
     * @return the poller, {@code null} with PUSH delivery
     */
    public static SsfPoller poller(String name, SsfTransmitterProperties properties, SsfHttpClient httpClient,
            SsfTransmitterTokenProvider tokenProvider, SsfSetProcessor processor, SsfReceiverStream receiverStream,
            SsfReceiverMetrics metrics, SsfPollAckStore ackStore) {
        if (properties.getDeliveryMethod() != SsfDeliveryMethod.POLL) {
            return null;
        }
        SsfTransmitterProperties.Poll poll = properties.getPoll();
        SsfPoller poller = new SsfPoller(httpClient, tokenProvider, pollEndpoint(name, properties, receiverStream),
                processor);
        if (ackStore != null) {
            poller.setAckStore(ackStore);
        }
        poller.setAllowEmptyResponse(poll.isAllowEmptyResponse());
        if (poll.isLongPolling()) {
            poller.setLongPolling(poll.getLongPollingHold());
        }
        poller.setUriPolicy(uriPolicy(properties));
        poller.setTransmitter(properties.getTransmitterIssuer());
        poller.setMetrics((metrics != null) ? metrics : SsfReceiverMetrics.NOOP);
        poller.setInterval(poll.getInterval());
        poller.setInitialDelay(poll.getInitialDelay());
        poller.setMaxEvents(poll.getMaxEvents());
        poller.setRateLimitFallback(poll.getRateLimit().getFallbackBackoff());
        poller.setMaxPause(poll.getRateLimit().getMaxBackoff());
        return poller;
    }

    /**
     * A builder with every part of the transmitter built from its properties.
     */
    public static SsfTransmitter.Builder builder(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient, SsfSetProcessor processor, SsfReceiverMetrics metrics) {
        return builder(name, properties, httpClient, processor, metrics, null);
    }

    /**
     * A builder with every part of the transmitter built from its properties.
     * @param ackStore keeps the acknowledgements a poller owes the transmitter,
     * {@code null} for the in-memory default
     */
    public static SsfTransmitter.Builder builder(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient, SsfSetProcessor processor, SsfReceiverMetrics metrics, SsfPollAckStore ackStore) {
        return builder(name, properties, httpClient, processor, metrics, ackStore, null);
    }

    /**
     * A builder with every part of the transmitter built from its properties.
     * @param ackStore keeps the acknowledgements a poller owes the transmitter,
     * {@code null} for the in-memory default
     * @param http the {@code easyssf.receiver.http.*} properties, for the
     * {@link #pollHttpClient poll client} of a long polling transmitter; {@code null} for
     * their defaults
     */
    public static SsfTransmitter.Builder builder(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient, SsfSetProcessor processor, SsfReceiverMetrics metrics, SsfPollAckStore ackStore,
            SsfReceiverProperties.Http http) {
        return builder(name, properties, httpClient, processor, metrics, ackStore, http, null);
    }

    /**
     * A builder with every part of the transmitter built from its properties.
     * @param ackStore keeps the acknowledgements a poller owes the transmitter,
     * {@code null} for the in-memory default
     * @param http the {@code easyssf.receiver.http.*} properties, for the
     * {@link #pollHttpClient poll client} of a long polling transmitter; {@code null} for
     * their defaults
     * @param sslBundle the {@link #sslBundle SSL bundle} of the {@code http} properties,
     * for that poll client as well; {@code null} for the default of the JDK
     */
    public static SsfTransmitter.Builder builder(String name, SsfTransmitterProperties properties,
            SsfHttpClient httpClient, SsfSetProcessor processor, SsfReceiverMetrics metrics, SsfPollAckStore ackStore,
            SsfReceiverProperties.Http http, SslBundle sslBundle) {
        SsfReceiverStream receiverStream = new SsfReceiverStream();
        SsfTransmitterMetadataResolver metadataResolver = metadataResolver(name, properties, httpClient);
        SsfTransmitterTokenProvider tokenProvider = tokenProvider(name, properties, httpClient);
        SsfStreamClient streamClient = streamClient(httpClient, tokenProvider, metadataResolver);
        return SsfTransmitter.builder(name, issuer(name, properties))
            .metadataResolver(metadataResolver)
            .verifier(verifier(name, properties, httpClient, metadataResolver, receiverStream))
            .tokenProvider(tokenProvider)
            .streamClient(streamClient)
            .receiverStream(receiverStream)
            .streamVerification(streamVerification(receiverStream))
            .streamRegistrar(streamRegistrar(name, properties, streamClient, receiverStream))
            .poller(poller(name, properties, pollHttpClient(name, properties, httpClient, http, sslBundle),
                    tokenProvider, processor, receiverStream, metrics, ackStore), properties.getPoll().isAutoStartup())
            .pushAuthorizationHeader(properties.getPush().getExpectedAuthHeader())
            .subjectIssuers(properties.getSubjectIssuers());
    }

    /**
     * The audiences of the SETs of a registered or looked-up stream: the transmitter
     * tells them with the stream configuration (SSF 1.0, section 8.1.1, {@code aud}).
     * Until the stream is known a SET cannot be checked, so it is left to the redelivery
     * instead of being accepted blindly; a stream without {@code aud} accepts any
     * audience only with {@code set-validation.allow-any-audience}.
     */
    private static Supplier<List<String>> streamAudience(String name, SsfTransmitterProperties properties,
            SsfReceiverStream receiverStream) {
        boolean anyAudience = properties.getSetValidation().isAllowAnyAudience();
        String transmitter = describe(name, properties.getTransmitterIssuer());
        return () -> {
            if (receiverStream.getConfiguration().isEmpty()) {
                throw new SsfTransmitterUnavailableException("The stream at " + transmitter
                        + " is not registered yet, so the audience of SETs cannot be checked", null);
            }
            List<String> audience = receiverStream.getAudience();
            if (audience.isEmpty() && !anyAudience) {
                throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_AUDIENCE,
                        "The stream at " + transmitter + " has no audience (aud), set " + prefix(name)
                                + "expected-audience or " + prefix(name) + "set-validation.allow-any-audience");
            }
            return audience;
        };
    }

    public static boolean registersStream(SsfTransmitterProperties properties) {
        SsfTransmitterProperties.Stream stream = properties.getStream();
        return stream.getManagement() == SsfTransmitterProperties.Stream.Management.RECEIVER
                || StringUtils.hasText(stream.getId());
    }

    private static SsfStreamRequest desiredStream(String name, SsfTransmitterProperties properties) {
        SsfTransmitterProperties.Stream stream = properties.getStream();
        if (stream.getEventsRequested().isEmpty()) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "stream.events-requested",
                    stream.getEventsRequested(), "A stream managed by the receiver has to request at least one event");
        }
        if (properties.getDeliveryMethod() == SsfDeliveryMethod.POLL) {
            return SsfStreamRequest.poll(stream.getEventsRequested(), stream.getDescription());
        }
        URI deliveryEndpointUrl = properties.getPush().getDeliveryEndpointUrl();
        if (deliveryEndpointUrl == null) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "push.delivery-endpoint-url", null,
                    "A stream managed by the receiver needs the URL under which the transmitter reaches the "
                            + "push endpoint of this application");
        }
        String authorizationHeader = properties.getPush().getExpectedAuthHeader();
        return SsfStreamRequest.push(deliveryEndpointUrl,
                StringUtils.hasText(authorizationHeader) ? authorizationHeader : null, stream.getEventsRequested(),
                stream.getDescription());
    }

    private static Supplier<URI> pollEndpoint(String name, SsfTransmitterProperties properties,
            SsfReceiverStream receiverStream) {
        URI configured = properties.getPoll().getEndpointUrl();
        if (configured != null) {
            try {
                uriPolicy(properties).checkEndpoint(configured, "The poll endpoint");
            }
            catch (IllegalArgumentException ex) {
                throw new InvalidConfigurationPropertyValueException(prefix(name) + "poll.endpoint-url", configured,
                        ex.getMessage());
            }
            return () -> configured;
        }
        if (!registersStream(properties)) {
            throw new InvalidConfigurationPropertyValueException(prefix(name) + "poll.endpoint-url", null,
                    "POLL delivery needs the poll endpoint of the stream: set " + prefix(name) + "poll.endpoint-url, "
                            + prefix(name) + "stream.id or " + prefix(name) + "stream.management=receiver");
        }
        return () -> receiverStream.getConfiguration()
            .filter((stream) -> SsfDeliveryMethod.POLL.uri().equals(stream.deliveryMethod()))
            .map(SsfStreamConfiguration::deliveryEndpointUrl)
            .orElse(null);
    }

    private static Supplier<String> jwkSetUri(String name, SsfTransmitterProperties properties,
            SsfTransmitterMetadataResolver metadataResolver) {
        URI configured = properties.getTransmitterJwksUrl();
        if (configured != null) {
            try {
                uriPolicy(properties).checkEndpoint(configured, "The JWK Set URL");
            }
            catch (IllegalArgumentException ex) {
                throw new InvalidConfigurationPropertyValueException(prefix(name) + "transmitter-jwks-url", configured,
                        ex.getMessage());
            }
            return configured::toString;
        }
        return () -> {
            URI discovered = metadataResolver.resolve().jwksUri();
            if (discovered == null) {
                throw new IllegalStateException("The SSF transmitter metadata has no jwks_uri, configure "
                        + prefix(name) + "transmitter-jwks-url");
            }
            return discovered.toString();
        };
    }

    private static String describe(String name, String issuer) {
        return SsfTransmitter.DEFAULT_NAME.equals(name) ? issuer : "'" + name + "' (" + issuer + ")";
    }

}
