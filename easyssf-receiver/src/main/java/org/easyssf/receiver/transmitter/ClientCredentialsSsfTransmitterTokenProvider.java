package org.easyssf.receiver.transmitter;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECKey;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpException;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jose.util.X509CertUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * {@link SsfTransmitterTokenProvider} that obtains access tokens with the OAuth2 client
 * credentials grant and caches them until shortly before they expire.
 *
 * <p>
 * The client authenticates with its secret ({@code client_secret_basic}, or
 * {@code client_secret_post} with {@link #setAuthenticateWithRequestBody}), or with its
 * TLS client certificate, see {@link #withTlsClientAuthentication}, or with a JWT it
 * signs with its private key, see {@link #withPrivateKeyJwt}, or with a JWT of the
 * platform it runs on, see {@link #withClientAssertion}.
 */
public class ClientCredentialsSsfTransmitterTokenProvider implements SsfTransmitterTokenProvider {

    private static final Logger logger = LoggerFactory.getLogger(ClientCredentialsSsfTransmitterTokenProvider.class);

    private static final Duration DEFAULT_EXPIRY_SAFETY_WINDOW = Duration.ofSeconds(30);

    private static final String CLIENT_ASSERTION_TYPE = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";

    private static final Duration CLIENT_ASSERTION_LIFETIME = Duration.ofSeconds(60);

    private final SsfHttpClient httpClient;

    private final URI tokenUri;

    private final String clientId;

    private final String clientSecret;

    private Collection<String> scopes = List.of();

    private boolean authenticateWithRequestBody;

    private Clock clock = Clock.systemUTC();

    private final ReentrantLock lock = new ReentrantLock();

    private String accessToken;

    private Instant expiresAt = Instant.MIN;

    private Duration expirySafetyWindow = DEFAULT_EXPIRY_SAFETY_WINDOW;

    private Map<String, String> additionalParameters = Map.of();

    private PrivateKey assertionKey;

    private String assertionKeyId;

    private Base64URL assertionCertificateThumbprint;

    private JWSAlgorithm assertionAlgorithm;

    private String assertionAudience;

    private SsfClientAssertionProvider assertionProvider;

    /**
     * A provider for a client that authenticates with its secret.
     */
    public ClientCredentialsSsfTransmitterTokenProvider(SsfHttpClient httpClient, URI tokenUri, String clientId,
            String clientSecret) {
        this(httpClient, tokenUri, requireClientId(clientId), clientSecret, false);
    }

    private static String requireClientId(String clientId) {
        SsfAssert.hasText(clientId, "clientId must not be empty");
        return clientId;
    }

    private ClientCredentialsSsfTransmitterTokenProvider(SsfHttpClient httpClient, URI tokenUri, String clientId,
            String clientSecret, boolean tlsClientAuthentication) {
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        SsfAssert.notNull(tokenUri, "tokenUri must not be null");
        if (!tlsClientAuthentication) {
            SsfAssert.hasText(clientSecret, "clientSecret must not be empty");
        }
        this.httpClient = httpClient;
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    /**
     * A provider for a client that authenticates with its X.509 certificate in the TLS
     * handshake, OAuth 2.0 Mutual-TLS Client Authentication (RFC 8705, section 2): the
     * methods {@code tls_client_auth} and {@code self_signed_tls_client_auth}, which
     * differ only in how the authorization server checks the certificate. The token
     * request names the client with {@code client_id} (RFC 8705, section 2) and carries
     * no secret.
     *
     * <p>
     * The certificate is not part of the request, the HTTP client presents it: use a
     * client with the key material, for example a
     * {@link org.easyssf.core.http.JdkSsfHttpClient} built with an {@code SSLContext}.
     * The access tokens of such a client are usually bound to its certificate (RFC 8705,
     * section 3), so the calls to the transmitter have to present it as well: give the
     * stream client and the poller the same HTTP client.
     * @param tokenUri the token endpoint; of an authorization server that publishes
     * {@code mtls_endpoint_aliases} (RFC 8705, section 5) the {@code token_endpoint} of
     * those
     */
    public static ClientCredentialsSsfTransmitterTokenProvider withTlsClientAuthentication(SsfHttpClient httpClient,
            URI tokenUri, String clientId) {
        return new ClientCredentialsSsfTransmitterTokenProvider(httpClient, tokenUri, requireClientId(clientId), null,
                true);
    }

    /**
     * A provider for a client that authenticates with a JWT it is given instead of one it
     * signs (RFC 7523, section 2.2): the token of the workload that the platform issues,
     * such as the projected service account token of a Kubernetes pod, accepted by an
     * authorization server that federates with the issuer of the platform. The assertion
     * is asked for with every token request.
     * @param clientId the client id to send as {@code client_id}; {@code null} to send
     * none, for an authorization server that tells the client by the assertion alone
     * @param assertionProvider where the assertion comes from, for example a
     * {@link FileSsfClientAssertionProvider}
     */
    public static ClientCredentialsSsfTransmitterTokenProvider withClientAssertion(SsfHttpClient httpClient,
            URI tokenUri, String clientId, SsfClientAssertionProvider assertionProvider) {
        SsfAssert.notNull(assertionProvider, "assertionProvider must not be null");
        ClientCredentialsSsfTransmitterTokenProvider provider = new ClientCredentialsSsfTransmitterTokenProvider(
                httpClient, tokenUri, (clientId != null && !clientId.isBlank()) ? clientId : null, null, true);
        provider.assertionProvider = assertionProvider;
        return provider;
    }

    /**
     * A provider for a client that authenticates with a JWT it signs with its private
     * key, the method {@code private_key_jwt} (OpenID Connect Core 1.0, section 9; RFC
     * 7523, sections 2.2 and 3). The authorization server verifies the JWT with the
     * public key registered for the client, as a certificate or in its JWK Set. Every
     * token request carries a new assertion that is valid for a minute from now
     * ({@code iat}, {@code nbf}, {@code exp}), with the client id as {@code iss} and
     * {@code sub}, a {@code jti} of its own and the token endpoint as {@code aud}, unless
     * {@link #setClientAssertionAudience another audience} is set. For an authorization
     * server that finds the key by its certificate, Microsoft Entra ID for instance, see
     * {@link #setClientAssertionCertificate}.
     * @param privateKey the RSA or EC key to sign with. The algorithm is {@code RS256}
     * for an RSA key and {@code ES256}, {@code ES384} or {@code ES512} by the curve of an
     * EC key, unless {@link #setClientAssertionAlgorithm another one} is set. A key of
     * the curve P-256 is used with a warning, as {@code ES256} is being deprecated
     * (draft-jones-jose-update-alg-recommendations); prefer an RSA key of 3072 bits or
     * more or the curve P-384.
     * @param keyId the {@code kid} header of the assertion, by which an authorization
     * server picks the key from the JWK Set of the client; {@code null} to send none
     */
    public static ClientCredentialsSsfTransmitterTokenProvider withPrivateKeyJwt(SsfHttpClient httpClient, URI tokenUri,
            String clientId, PrivateKey privateKey, String keyId) {
        SsfAssert.notNull(privateKey, "privateKey must not be null");
        ClientCredentialsSsfTransmitterTokenProvider provider = new ClientCredentialsSsfTransmitterTokenProvider(
                httpClient, tokenUri, requireClientId(clientId), null, true);
        provider.assertionAlgorithm = defaultAlgorithm(privateKey);
        if (JWSAlgorithm.ES256.equals(provider.assertionAlgorithm)) {
            // draft-jones-jose-update-alg-recommendations-00, section 3.1: deprecated
            logger.warn("The client assertions of " + clientId + " for " + SsfUris.forMessage(tokenUri)
                    + " are signed with ES256: algorithms on 256-bit elliptic curves are being deprecated "
                    + "for JOSE, use an RSA key of 3072 bits or more or an EC key of the curve P-384 or P-521");
        }
        provider.assertionKey = privateKey;
        provider.assertionKeyId = (keyId != null && !keyId.isBlank()) ? keyId : null;
        return provider;
    }

    private static JWSAlgorithm defaultAlgorithm(PrivateKey privateKey) {
        if ("RSA".equals(privateKey.getAlgorithm())) {
            return JWSAlgorithm.RS256;
        }
        if (privateKey instanceof ECKey ecKey) {
            // RFC 7518, section 3.4: the curve decides the algorithm
            switch (ecKey.getParams().getOrder().bitLength()) {
                case 256:
                    return JWSAlgorithm.ES256;
                case 384:
                    return JWSAlgorithm.ES384;
                case 521:
                    return JWSAlgorithm.ES512;
                default:
            }
        }
        throw new IllegalArgumentException(
                "privateKey must be an RSA key or an EC key of the curve P-256, P-384 or P-521, not a "
                        + privateKey.getAlgorithm() + " key");
    }

    /**
     * @param algorithm the JWS algorithm of the client assertion, when the default for
     * the key does not suit the authorization server: {@code RS256}, {@code RS384},
     * {@code RS512}, {@code PS256}, {@code PS384} or {@code PS512} for an RSA key
     */
    public void setClientAssertionAlgorithm(String algorithm) {
        SsfAssert.hasText(algorithm, "algorithm must not be empty");
        SsfAssert.isTrue(this.assertionKey != null, "The client does not authenticate with private_key_jwt");
        JWSAlgorithm parsed = JWSAlgorithm.parse(algorithm);
        SsfAssert.isTrue(
                parsed.equals(defaultAlgorithm(this.assertionKey))
                        || ("RSA".equals(this.assertionKey.getAlgorithm()) && JWSAlgorithm.Family.RSA.contains(parsed)),
                "The algorithm " + algorithm + " does not fit the " + this.assertionKey.getAlgorithm()
                        + " key of the client");
        this.assertionAlgorithm = parsed;
    }

    /**
     * Makes the client assertion name the certificate of its key, for an authorization
     * server that has a certificate registered for the client and finds it by its
     * thumbprint instead of a {@code kid}: the assertion carries the {@code x5t#S256}
     * header, the SHA-256 thumbprint of the DER encoding of the certificate (RFC 7515,
     * section 4.1.8). Microsoft Entra ID requires it ("Microsoft identity platform
     * certificate credentials", which also asks for the algorithm {@code PS256}, see
     * {@link #setClientAssertionAlgorithm}). The {@code kid} is sent as well if one was
     * given.
     * @param certificate the certificate of the private key the assertion is signed with;
     * {@code null} to name none
     * @throws IllegalArgumentException if the certificate is not the one of the key
     */
    public void setClientAssertionCertificate(X509Certificate certificate) {
        SsfAssert.isTrue(this.assertionKey != null, "The client does not authenticate with private_key_jwt");
        if (certificate == null) {
            this.assertionCertificateThumbprint = null;
            return;
        }
        // signed and verified rather than compared: a key in a key store or a hardware
        // module does not show its material
        boolean keyOfCertificate;
        try {
            JWSObject probe = new JWSObject(new JWSHeader(this.assertionAlgorithm), new Payload("easyssf"));
            probe.sign(signer());
            // by the type of the key and not from the factory of Nimbus, whose verifier
            // for an Edwards curve needs Google Tink: a native image does not build
            // without a class that is referred to
            JWSVerifier verifier = (certificate.getPublicKey() instanceof ECPublicKey ecKey) ? new ECDSAVerifier(ecKey)
                    : (certificate.getPublicKey() instanceof RSAPublicKey rsaKey) ? new RSASSAVerifier(rsaKey) : null;
            keyOfCertificate = verifier != null && probe.verify(verifier);
        }
        catch (JOSEException ex) {
            // a certificate for a key of another type
            keyOfCertificate = false;
        }
        SsfAssert.isTrue(keyOfCertificate, "The certificate " + certificate.getSubjectX500Principal().getName()
                + " is not the one of the private key of the client");
        this.assertionCertificateThumbprint = X509CertUtils.computeSHA256Thumbprint(certificate);
    }

    private JWSSigner signer() throws JOSEException {
        return (this.assertionKey instanceof ECPrivateKey ecKey) ? new ECDSASigner(ecKey)
                : new RSASSASigner(this.assertionKey);
    }

    /**
     * @param audience the {@code aud} of the client assertion, for an authorization
     * server that expects its issuer identifier there instead of the token endpoint;
     * {@code null} for the token endpoint. Without effect on an assertion
     * {@link #withClientAssertion the client is given}.
     */
    public void setClientAssertionAudience(String audience) {
        this.assertionAudience = (audience != null && !audience.isBlank()) ? audience : null;
    }

    public void setScopes(Collection<String> scopes) {
        this.scopes = (scopes != null) ? List.copyOf(scopes) : List.of();
    }

    /**
     * Whether the client credentials are sent in the request body
     * ({@code client_secret_post}) instead of with HTTP basic authentication
     * ({@code client_secret_basic}). Without effect on a client that authenticates
     * {@link #withTlsClientAuthentication with its certificate} or with a JWT
     * ({@link #withPrivateKeyJwt}, {@link #withClientAssertion}).
     */
    public void setAuthenticateWithRequestBody(boolean authenticateWithRequestBody) {
        this.authenticateWithRequestBody = authenticateWithRequestBody;
    }

    /**
     * @param expirySafetyWindow how long before its expiry a token is renewed, 30 seconds
     * by default; never more than a quarter of the token's lifetime
     */
    public void setExpirySafetyWindow(Duration expirySafetyWindow) {
        SsfAssert.isTrue(expirySafetyWindow != null && !expirySafetyWindow.isNegative(),
                "expirySafetyWindow must not be negative");
        this.expirySafetyWindow = expirySafetyWindow;
    }

    /**
     * @param additionalParameters form parameters to send with the token request in
     * addition to the grant, for extensions of the token endpoint
     */
    public void setAdditionalParameters(Map<String, String> additionalParameters) {
        SsfAssert.notNull(additionalParameters, "additionalParameters must not be null");
        this.additionalParameters = Map.copyOf(additionalParameters);
    }

    public void setClock(Clock clock) {
        SsfAssert.notNull(clock, "clock must not be null");
        this.clock = clock;
    }

    @Override
    public void invalidate() {
        this.lock.lock();
        try {
            this.accessToken = null;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public String getAccessToken() {
        // a lock, not a monitor: the token request blocks, and a virtual thread waiting
        // for it must not pin its carrier (Java 21 to 23)
        this.lock.lock();
        try {
            if (this.accessToken == null || !this.clock.instant().isBefore(this.expiresAt)) {
                requestToken();
            }
            return this.accessToken;
        }
        finally {
            this.lock.unlock();
        }
    }

    /**
     * The JWT the client authenticates with: RFC 7523, section 3 for the claims, a new
     * {@code jti} each time, as the authorization server may refuse a second use. The
     * {@code typ} header and {@code nbf} are optional there; Microsoft Entra ID lists
     * both for its certificate credentials.
     */
    private String clientAssertion() {
        Instant now = this.clock.instant();
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(this.clientId)
            .subject(this.clientId)
            .audience((this.assertionAudience != null) ? this.assertionAudience : this.tokenUri.toString())
            .jwtID(UUID.randomUUID().toString())
            .issueTime(Date.from(now))
            .notBeforeTime(Date.from(now))
            .expirationTime(Date.from(now.plus(CLIENT_ASSERTION_LIFETIME)))
            .build();
        JWSHeader header = new JWSHeader.Builder(this.assertionAlgorithm).type(JOSEObjectType.JWT)
            .keyID(this.assertionKeyId)
            .x509CertSHA256Thumbprint(this.assertionCertificateThumbprint)
            .build();
        SignedJWT assertion = new SignedJWT(header, claims);
        try {
            assertion.sign(signer());
        }
        catch (JOSEException ex) {
            throw new SsfTransmitterUnavailableException(
                    "Could not sign the client assertion for the token endpoint " + SsfUris.forMessage(this.tokenUri),
                    ex);
        }
        return assertion.serialize();
    }

    private String providedClientAssertion() {
        String assertion;
        try {
            assertion = this.assertionProvider.getClientAssertion();
        }
        catch (RuntimeException ex) {
            throw new SsfTransmitterUnavailableException(
                    "Could not obtain the client assertion for the token endpoint " + SsfUris.forMessage(this.tokenUri),
                    ex);
        }
        if (assertion == null || assertion.isBlank()) {
            throw new SsfTransmitterUnavailableException(
                    "There is no client assertion for the token endpoint " + SsfUris.forMessage(this.tokenUri), null);
        }
        return assertion;
    }

    private void requestToken() {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "client_credentials");
        if (!this.scopes.isEmpty()) {
            form.put("scope", String.join(" ", this.scopes));
        }
        this.additionalParameters.forEach(form::putIfAbsent);
        SsfHttpRequest request = SsfHttpRequest.of("POST", this.tokenUri).withHeader("Accept", "application/json");
        if (this.assertionKey != null || this.assertionProvider != null) {
            // RFC 7523, section 2.2; client_id is not needed, but some servers ask for it
            if (this.clientId != null) {
                form.put("client_id", this.clientId);
            }
            form.put("client_assertion_type", CLIENT_ASSERTION_TYPE);
            form.put("client_assertion",
                    (this.assertionProvider != null) ? providedClientAssertion() : clientAssertion());
        }
        else if (this.clientSecret == null) {
            // RFC 8705, section 2: the certificate authenticates, client_id tells whose
            form.put("client_id", this.clientId);
        }
        else if (this.authenticateWithRequestBody) {
            form.put("client_id", this.clientId);
            form.put("client_secret", this.clientSecret);
        }
        else {
            // RFC 6749, section 2.3.1: client identifier and secret are form-urlencoded
            // before they are joined, the authorization server decodes them
            String credentials = URLEncoder.encode(this.clientId, StandardCharsets.UTF_8) + ":"
                    + URLEncoder.encode(this.clientSecret, StandardCharsets.UTF_8);
            request = request.withHeader("Authorization",
                    "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        }
        String body = form.entrySet()
            .stream()
            .map((parameter) -> parameter.getKey() + "="
                    + URLEncoder.encode(parameter.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
        Map<String, Object> response;
        try {
            SsfHttpResponse httpResponse = this.httpClient
                .execute(request.withBody("application/x-www-form-urlencoded", body));
            if (!httpResponse.isSuccessful()) {
                throw new SsfHttpException("the token endpoint answered with status " + httpResponse.status());
            }
            response = JSONObjectUtils.parse(httpResponse.body());
        }
        catch (Exception ex) {
            // what went wrong is said with the message if it is one of easyssf, and by
            // the type of the exception otherwise: an HTTP client may name the URL it
            // called, and this message is what a poll that needed the token fails with
            throw new SsfTransmitterUnavailableException(
                    "Could not obtain an access token for the SSF transmitter from " + SsfUris.forMessage(this.tokenUri)
                            + ": " + SsfUris.reasonOf(ex),
                    ex);
        }
        if (!(response.get("access_token") instanceof String token) || token.isBlank()) {
            throw new SsfTransmitterUnavailableException(
                    "The token response of " + SsfUris.forMessage(this.tokenUri) + " has no access_token", null);
        }
        long expiresIn = (response.get("expires_in") instanceof Number seconds) ? seconds.longValue() : 60;
        this.accessToken = token;
        // renew ahead of the expiry, but still use a short-lived token for most of its
        // lifetime
        Duration safetyWindow = Duration.ofSeconds(Math.min(this.expirySafetyWindow.toSeconds(), expiresIn / 4));
        this.expiresAt = this.clock.instant().plusSeconds(expiresIn).minus(safetyWindow);
    }

}
