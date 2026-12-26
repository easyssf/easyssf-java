package org.easyssf.test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;

import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfUnicode;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.factories.DefaultJWSVerifierFactory;
import com.nimbusds.jose.jwk.AsymmetricJWK;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jose.util.JSONArrayUtils;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jose.util.X509CertUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

/**
 * A minimal SSF transmitter / identity provider for tests: publishes transmitter metadata
 * and a JWK Set over HTTP, signs SETs and access tokens, issues access tokens for the
 * client credentials grant and offers stream management and a poll endpoint that behave
 * like the ones of Keycloak.
 *
 * <p>
 * The client authenticates at the token endpoint with {@link #CLIENT_SECRET its secret}
 * ({@code client_secret_basic} or {@code client_secret_post}) unless the transmitter is
 * told to require a signed assertion ({@link #requirePrivateKeyJwt(JWK...)}), an
 * assertion of the platform ({@link #requireClientAssertion}) or, when it serves over TLS
 * ({@link #TestTransmitter(MetadataLocation, SSLContext)}), a client certificate
 * ({@link #requireClientCertificate(X509Certificate)}).
 */
public final class TestTransmitter implements AutoCloseable {

    public static final String AUDIENCE = "https://receiver.example";

    public static final String CLIENT_ID = "receiver";

    public static final String CLIENT_SECRET = "receiver-secret";

    public static final String ACCESS_TOKEN = "transmitter-access-token";

    private static final String JWT_BEARER = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";

    private final Map<String, String> documents = new ConcurrentHashMap<>();

    private final List<Map<String, Object>> streams = new CopyOnWriteArrayList<>();

    private final Map<String, String> pushAuthorizationHeaders = new ConcurrentHashMap<>();

    /**
     * guarded by queueLock; a lock rather than synchronized, which pins virtual threads
     * before JDK 24
     */
    private final Map<String, String> queuedSets = new LinkedHashMap<>();

    private final ReentrantLock queueLock = new ReentrantLock();

    private final Condition setQueued = this.queueLock.newCondition();

    private final List<String> acknowledgedSets = new CopyOnWriteArrayList<>();

    private final Map<String, Object> reportedErrors = new ConcurrentHashMap<>();

    private final List<String> verificationRequests = new CopyOnWriteArrayList<>();

    private final List<Map<String, Object>> removedSubjects = new CopyOnWriteArrayList<>();

    private final List<Map<String, Object>> addedSubjects = new CopyOnWriteArrayList<>();

    private final AtomicInteger tokenRequests = new AtomicInteger();

    private final AtomicInteger pollRequests = new AtomicInteger();

    private volatile Map<String, Object> lastPollRequest = Map.of();

    private volatile Duration longPollHold = Duration.ZERO;

    private volatile boolean available = true;

    private volatile String validAccessToken = ACCESS_TOKEN;

    private volatile String streamIssuer;

    private volatile boolean severalStreamsAllowed;

    private volatile String lastUserAgent;

    private volatile ClientAuthentication clientAuthentication = ClientAuthentication.CLIENT_SECRET;

    private volatile List<JWK> clientKeys = List.of();

    private volatile String assertionIssuer;

    private volatile String assertionSubject;

    private volatile X509Certificate clientCertificate;

    /** the certificate the access token was issued to (RFC 8705, section 3) */
    private volatile X509Certificate boundCertificate;

    private final Set<String> usedAssertionIds = ConcurrentHashMap.newKeySet();

    private final List<String> clientAuthenticationFailures = new CopyOnWriteArrayList<>();

    private final HttpServer server;

    private final RSAKey key;

    private final String issuer;

    public TestTransmitter() {
        this(MetadataLocation.SSF);
    }

    public TestTransmitter(MetadataLocation metadataLocation) {
        this(metadataLocation, null);
    }

    /**
     * A transmitter that serves over TLS, at an {@code https} issuer on {@code 127.0.0.1}
     * the certificate has to be valid for. It asks every client for a certificate without
     * requiring one: a client without certificate is refused where one is needed, at the
     * token endpoint once {@link #requireClientCertificate(X509Certificate)} was called,
     * and a client with a certificate the context does not trust fails the handshake.
     * @param metadataLocation where the metadata is published
     * @param sslContext the key and certificate of the transmitter and the certificates
     * of the clients it trusts, {@code null} to serve plain {@code http}
     * @see TestTlsIdentity
     */
    public TestTransmitter(MetadataLocation metadataLocation, SSLContext sslContext) {
        try {
            this.key = generateKey(2048, "test-key");
            InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
            if (sslContext != null) {
                HttpsServer httpsServer = HttpsServer.create(address, 0);
                httpsServer.setHttpsConfigurator(new HttpsConfigurator(sslContext) {

                    @Override
                    public void configure(HttpsParameters params) {
                        SSLParameters sslParameters = getSSLContext().getDefaultSSLParameters();
                        sslParameters.setWantClientAuth(true);
                        params.setSSLParameters(sslParameters);
                    }

                });
                this.server = httpsServer;
            }
            else {
                this.server = HttpServer.create(address, 0);
            }
            // one thread per request, so that a held poll request does not block the
            // others
            this.server.setExecutor(
                    Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("test-transmitter-", 0).factory()));
            this.server.createContext("/", (exchange) -> {
                try {
                    handle(exchange);
                }
                catch (Exception ex) {
                    respond(exchange, 500, JSONObjectUtils.toJSONString(Map.of("error", String.valueOf(ex))));
                }
            });
            this.server.start();
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        String base = ((sslContext != null) ? "https" : "http") + "://127.0.0.1:" + this.server.getAddress().getPort();
        this.issuer = base + "/realms/test";
        publishJwks(this.key);
        publishMetadata(metadataLocation);
    }

    private void handle(HttpExchange exchange) throws Exception {
        String path = exchange.getRequestURI().getPath();
        this.lastUserAgent = exchange.getRequestHeaders().getFirst("User-Agent");
        String method = exchange.getRequestMethod();
        String document = this.documents.get(path);
        if (document != null) {
            respond(exchange, 200, document);
            return;
        }
        if (!path.startsWith("/realms/test/")) {
            respond(exchange, 404, null);
            return;
        }
        if (!this.available) {
            respond(exchange, 503, null);
            return;
        }
        String endpoint = path.substring("/realms/test/".length());
        if (endpoint.equals("token")) {
            Map<String, String> form = form(
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String failure = authenticateClient(exchange, form);
            if (failure != null) {
                this.clientAuthenticationFailures.add(failure);
                respond(exchange, 401,
                        JSONObjectUtils.toJSONString(Map.of("error", "invalid_client", "error_description", failure)));
                return;
            }
            if (!"client_credentials".equals(form.get("grant_type"))) {
                respond(exchange, 400, JSONObjectUtils.toJSONString(Map.of("error", "unsupported_grant_type")));
                return;
            }
            // RFC 8705, section 3: the token is bound to the certificate it was issued to
            this.boundCertificate = (this.clientAuthentication == ClientAuthentication.TLS_CLIENT_AUTH)
                    ? peerCertificate(exchange) : null;
            this.tokenRequests.incrementAndGet();
            respond(exchange, 200, JSONObjectUtils.toJSONString(
                    Map.of("access_token", this.validAccessToken, "token_type", "Bearer", "expires_in", 300)));
            return;
        }
        if (!("Bearer " + this.validAccessToken).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, 401, null);
            return;
        }
        X509Certificate boundCertificate = this.boundCertificate;
        if (boundCertificate != null && !boundCertificate.equals(peerCertificate(exchange))) {
            // RFC 8705, section 3: the token is of no use without the certificate it is
            // bound to
            this.clientAuthenticationFailures
                .add("The access token is bound to a certificate the client did not present at " + endpoint);
            exchange.getResponseHeaders().add("WWW-Authenticate", "Bearer error=\"invalid_token\"");
            respond(exchange, 401, null);
            return;
        }
        String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, Object> request = requestBody.isBlank() ? Map.of() : JSONObjectUtils.parse(requestBody);
        String query = exchange.getRequestURI().getQuery();
        String streamId = (query != null && query.startsWith("stream_id=")) ? query.substring("stream_id=".length())
                : (String) request.get("stream_id");
        switch (endpoint) {
            case "streams" -> handleStreams(exchange, method, streamId, request);
            case "streams/status" -> respond(exchange, (findStream(streamId) != null) ? 200 : 404,
                    JSONObjectUtils.toJSONString(Map.of("stream_id", String.valueOf(streamId), "status",
                            String.valueOf(request.getOrDefault("status", "enabled")))));
            case "verify" -> {
                this.verificationRequests.add(String.valueOf(request.get("state")));
                respond(exchange, 204, null);
            }
            // a jti with a surrogate that has no pair is returned as it was queued
            case "poll" -> respond(exchange, 200,
                    SsfUnicode.escapeUnpairedSurrogates(JSONObjectUtils.toJSONString(poll(request))));
            case "subjects/add" -> {
                this.addedSubjects.add(subject(request));
                respond(exchange, 200, null);
            }
            case "subjects/remove" -> {
                this.removedSubjects.add(subject(request));
                respond(exchange, 204, null);
            }
            default -> respond(exchange, 404, null);
        }
    }

    /**
     * Authenticates the client of a token request.
     * @return why the client is refused, {@code null} if it is authenticated
     */
    private String authenticateClient(HttpExchange exchange, Map<String, String> form) {
        return switch (this.clientAuthentication) {
            case CLIENT_SECRET -> {
                String credentials = Base64.getEncoder()
                    .encodeToString((CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
                boolean authenticated = ("Basic " + credentials)
                    .equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        || (CLIENT_ID.equals(form.get("client_id")) && CLIENT_SECRET.equals(form.get("client_secret")));
                yield authenticated ? null : "The client secret is missing or wrong";
            }
            case PRIVATE_KEY_JWT -> verifyClientAssertion(form, CLIENT_ID, CLIENT_ID, true);
            case CLIENT_ASSERTION -> verifyClientAssertion(form, this.assertionIssuer, this.assertionSubject, false);
            case TLS_CLIENT_AUTH -> {
                // RFC 8705, section 2: the certificate in the handshake, client_id in the
                // request
                X509Certificate presented = peerCertificate(exchange);
                if (presented == null) {
                    yield "The client presented no certificate";
                }
                if (!presented.equals(this.clientCertificate)) {
                    yield "The certificate " + presented.getSubjectX500Principal().getName()
                            + " is not the one of the client";
                }
                yield CLIENT_ID.equals(form.get("client_id")) ? null : "client_id is missing or wrong";
            }
        };
    }

    /**
     * Verifies the assertion of a client that authenticates with a JWT (RFC 7523, section
     * 3): one it signed itself, {@code private_key_jwt} (OpenID Connect Core, section 9),
     * or one the platform it runs on issued for it.
     * @param issuer the expected {@code iss}: the client, or the platform
     * @param subject the expected {@code sub}: the client, or its name at the platform
     * @param once whether an assertion is taken only once, by its {@code jti}; the token
     * of a platform is presented until the platform replaces it
     */
    private String verifyClientAssertion(Map<String, String> form, String issuer, String subject, boolean once) {
        if (!JWT_BEARER.equals(form.get("client_assertion_type")) || form.get("client_assertion") == null) {
            return "client_assertion_type and client_assertion are required";
        }
        if (form.get("client_id") != null && !CLIENT_ID.equals(form.get("client_id"))) {
            return "client_id is wrong";
        }
        try {
            SignedJWT assertion = SignedJWT.parse(form.get("client_assertion"));
            boolean signed = false;
            boolean certificateNamed = false;
            boolean certificateRegistered = false;
            for (JWK clientKey : this.clientKeys) {
                String keyId = assertion.getHeader().getKeyID();
                if (clientKey.getX509CertSHA256Thumbprint() != null) {
                    // a certificate is found by its thumbprint alone, as Microsoft Entra
                    // ID does with the x5t#S256 header (RFC 7515, section 4.1.8)
                    certificateRegistered = true;
                    if (!clientKey.getX509CertSHA256Thumbprint()
                        .equals(assertion.getHeader().getX509CertSHA256Thumbprint())) {
                        continue;
                    }
                    certificateNamed = true;
                }
                else if (keyId != null && clientKey.getKeyID() != null && !keyId.equals(clientKey.getKeyID())) {
                    continue;
                }
                try {
                    signed = assertion.verify(new DefaultJWSVerifierFactory().createJWSVerifier(assertion.getHeader(),
                            ((AsymmetricJWK) clientKey).toPublicKey()));
                }
                catch (Exception ex) {
                    // a key of another type than the algorithm of the assertion
                }
                if (signed) {
                    break;
                }
            }
            if (!signed && certificateRegistered && !certificateNamed) {
                return "The client assertion does not name a certificate of the client in its x5t#S256 header";
            }
            if (!signed) {
                return "The client assertion is not signed with a key of " + (once ? "the client" : issuer);
            }
            JWTClaimsSet claims = assertion.getJWTClaimsSet();
            if (!issuer.equals(claims.getIssuer()) || !subject.equals(claims.getSubject())) {
                return once ? "iss and sub of the client assertion must be the client id"
                        : "iss and sub of the client assertion must be " + issuer + " and " + subject;
            }
            if (!claims.getAudience().contains(tokenUri()) && !claims.getAudience().contains(this.issuer)) {
                return "aud of the client assertion must be the token endpoint or the issuer";
            }
            if (claims.getExpirationTime() == null || !claims.getExpirationTime().after(new Date())) {
                return "The client assertion is expired";
            }
            if (once && (claims.getJWTID() == null || !this.usedAssertionIds.add(claims.getJWTID()))) {
                return "The client assertion has no jti or was used before";
            }
            return null;
        }
        catch (Exception ex) {
            return "The client assertion cannot be read: " + ex.getMessage();
        }
    }

    /**
     * @return the certificate the client presented in the TLS handshake, {@code null} if
     * none or if the transmitter serves plain {@code http}
     */
    private static X509Certificate peerCertificate(HttpExchange exchange) {
        if (!(exchange instanceof HttpsExchange httpsExchange)) {
            return null;
        }
        try {
            Certificate[] certificates = httpsExchange.getSSLSession().getPeerCertificates();
            return (certificates.length > 0 && certificates[0] instanceof X509Certificate certificate) ? certificate
                    : null;
        }
        catch (SSLPeerUnverifiedException ex) {
            return null;
        }
    }

    private static Map<String, String> form(String body) {
        Map<String, String> form = new LinkedHashMap<>();
        for (String parameter : body.split("&")) {
            int separator = parameter.indexOf('=');
            if (separator > 0) {
                form.put(URLDecoder.decode(parameter.substring(0, separator), StandardCharsets.UTF_8),
                        URLDecoder.decode(parameter.substring(separator + 1), StandardCharsets.UTF_8));
            }
        }
        return form;
    }

    private void handleStreams(HttpExchange exchange, String method, String streamId, Map<String, Object> request)
            throws IOException {
        Map<String, Object> stream = findStream(streamId);
        switch (method) {
            case "GET" -> {
                if (streamId == null) {
                    respond(exchange, 200, JSONArrayUtils.toJSONString(List.copyOf(this.streams)));
                }
                else {
                    respond(exchange, (stream != null) ? 200 : 404,
                            (stream != null) ? JSONObjectUtils.toJSONString(stream) : null);
                }
            }
            case "POST" -> {
                if (!this.streams.isEmpty() && !this.severalStreamsAllowed) {
                    respond(exchange, 409, JSONObjectUtils.toJSONString(Map.of("error", "stream_error",
                            "error_description", "Only one stream per receiver is allowed")));
                    return;
                }
                respond(exchange, 201, JSONObjectUtils.toJSONString(addStream(request)));
            }
            case "PATCH", "PUT" -> {
                if (stream == null) {
                    respond(exchange, 404, null);
                    return;
                }
                Map<String, Object> updated = new LinkedHashMap<>(stream);
                updated.putAll(request);
                this.streams.remove(stream);
                respond(exchange, 200, JSONObjectUtils.toJSONString(addStream(updated)));
            }
            case "DELETE" -> {
                this.streams.remove(stream);
                respond(exchange, (stream != null) ? 204 : 404, null);
            }
            default -> respond(exchange, 405, null);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> poll(Map<String, Object> request) throws InterruptedException {
        this.pollRequests.incrementAndGet();
        this.lastPollRequest = Map.copyOf(request);
        this.queueLock.lock();
        try {
            if (request.get(SsfDeliveryProtocol.ACK) instanceof List<?> acks) {
                acks.forEach((jti) -> {
                    if (this.queuedSets.remove(jti) != null) {
                        this.acknowledgedSets.add((String) jti);
                    }
                });
            }
            if (request.get(SsfDeliveryProtocol.SET_ERRS) instanceof Map<?, ?> errors) {
                ((Map<String, Object>) errors).forEach((jti, error) -> {
                    this.queuedSets.remove(jti);
                    this.reportedErrors.put(jti, error);
                });
            }
            int maxEvents = ((Number) request.getOrDefault(SsfDeliveryProtocol.MAX_EVENTS, 10)).intValue();
            // a long poll (returnImmediately false or absent, RFC 8936 section 2.5) is
            // held until a
            // SET is queued or the hold time elapses
            if (!Boolean.TRUE.equals(request.get(SsfDeliveryProtocol.RETURN_IMMEDIATELY)) && maxEvents > 0) {
                long remaining = this.longPollHold.toNanos();
                while (this.queuedSets.isEmpty() && remaining > 0) {
                    remaining = this.setQueued.awaitNanos(remaining);
                }
            }
            Map<String, Object> sets = new LinkedHashMap<>();
            this.queuedSets.entrySet()
                .stream()
                .limit(maxEvents)
                .forEach((set) -> sets.put(set.getKey(), set.getValue()));
            return Map.of(SsfDeliveryProtocol.SETS, sets, SsfDeliveryProtocol.MORE_AVAILABLE,
                    this.queuedSets.size() > sets.size());
        }
        finally {
            this.queueLock.unlock();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> subject(Map<String, Object> request) {
        return (request.get("subject") instanceof Map<?, ?> subject) ? (Map<String, Object>) subject : Map.of();
    }

    private Map<String, Object> findStream(String streamId) {
        return this.streams.stream()
            .filter((stream) -> stream.get("stream_id").equals(streamId))
            .findFirst()
            .orElse(null);
    }

    /**
     * Registers a stream the way the transmitter does for a create request: assigns the
     * identifier, the audience and, for POLL delivery, the poll endpoint.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> addStream(Map<String, Object> request) {
        Map<String, Object> stream = new LinkedHashMap<>(request);
        String streamId = (String) stream.computeIfAbsent("stream_id", (key) -> UUID.randomUUID().toString());
        stream.put("iss", (this.streamIssuer != null) ? this.streamIssuer : this.issuer);
        stream.put("aud", List.of(CLIENT_ID + "/" + streamId));
        stream.put("events_delivered", stream.getOrDefault("events_requested", List.of()));
        Map<String, Object> delivery = new LinkedHashMap<>((Map<String, Object>) stream.get("delivery"));
        // kept to itself, as transmitters do with the secret of the receiver
        Object authorizationHeader = delivery.remove("authorization_header");
        if (authorizationHeader instanceof String header) {
            this.pushAuthorizationHeaders.put(streamId, header);
        }
        if ("urn:ietf:rfc:8936".equals(delivery.get("method"))) {
            delivery.put("endpoint_url", pollUri());
        }
        stream.put("delivery", delivery);
        this.streams.add(stream);
        return stream;
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = (json != null) ? json.getBytes(StandardCharsets.UTF_8) : new byte[0];
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, (body.length > 0) ? body.length : -1);
        if (body.length > 0) {
            exchange.getResponseBody().write(body);
        }
        exchange.close();
    }

    /**
     * Makes the token, stream management and poll endpoints answer with 503.
     */
    public void setAvailable(boolean available) {
        this.available = available;
    }

    /**
     * Makes the token endpoint authenticate the client with {@code private_key_jwt} (RFC
     * 7523) and know no key of it, so that it refuses every assertion. Without this
     * method a call without arguments would be ambiguous between
     * {@link #requirePrivateKeyJwt(JWK...)} and
     * {@link #requirePrivateKeyJwt(X509Certificate...)}.
     */
    public void requirePrivateKeyJwt() {
        requirePrivateKeyJwt(new JWK[0]);
    }

    /**
     * Makes the token endpoint authenticate the client with {@code private_key_jwt} (RFC
     * 7523) instead of its secret: the token request has to carry a JWT signed with one
     * of the given keys, with the client id as {@code iss} and {@code sub}, the token
     * endpoint or the issuer as {@code aud}, an {@code exp} in the future and a
     * {@code jti} that was not used before.
     * @param clientKeys the public keys of the client
     */
    public void requirePrivateKeyJwt(JWK... clientKeys) {
        this.clientKeys = List.of(clientKeys);
        this.clientAuthentication = ClientAuthentication.PRIVATE_KEY_JWT;
    }

    /**
     * Makes the token endpoint authenticate the client with {@code private_key_jwt} like
     * an authorization server that has certificates registered for the client and finds
     * the one of an assertion by its thumbprint, as Microsoft Entra ID does: next to what
     * {@link #requirePrivateKeyJwt(JWK...)} asks for, the assertion has to name one of
     * the certificates in its {@code x5t#S256} header (RFC 7515, section 4.1.8) and to be
     * signed with its key. A {@code kid} does not find a certificate.
     * @param clientCertificates the certificates of the client
     */
    public void requirePrivateKeyJwt(X509Certificate... clientCertificates) {
        List<JWK> keys = new ArrayList<>();
        for (X509Certificate certificate : clientCertificates) {
            // not JWK.parse(certificate), which needs Bouncy Castle
            Base64URL thumbprint = X509CertUtils.computeSHA256Thumbprint(certificate);
            if (certificate.getPublicKey() instanceof RSAPublicKey rsaKey) {
                keys.add(new RSAKey.Builder(rsaKey).x509CertSHA256Thumbprint(thumbprint).build());
            }
            else if (certificate.getPublicKey() instanceof ECPublicKey ecKey) {
                keys.add(new ECKey.Builder(Curve.forECParameterSpec(ecKey.getParams()), ecKey)
                    .x509CertSHA256Thumbprint(thumbprint)
                    .build());
            }
            else {
                throw new IllegalArgumentException("Not a certificate of an RSA or EC key: " + certificate);
            }
        }
        this.clientKeys = List.copyOf(keys);
        this.clientAuthentication = ClientAuthentication.PRIVATE_KEY_JWT;
    }

    /**
     * Makes the token endpoint authenticate the client by a JWT the platform it runs on
     * issued for it (RFC 7523, section 2.2), such as the projected service account token
     * of a Kubernetes pod, instead of its secret: the transmitter federates with the
     * issuer of the platform. The token request has to carry a JWT signed with one of the
     * given keys, with the given {@code iss} and {@code sub}, the token endpoint or the
     * issuer of the transmitter as {@code aud} and an {@code exp} in the future. The same
     * JWT is accepted again until it expires, as the platform replaces it only then.
     * @param issuer the issuer of the platform, for Kubernetes the one of the cluster
     * @param subject the name of the client at the platform, for Kubernetes
     * {@code system:serviceaccount:<namespace>:<name>}
     * @param issuerKeys the public keys of the platform
     * @see #signClientAssertion
     */
    public void requireClientAssertion(String issuer, String subject, JWK... issuerKeys) {
        this.assertionIssuer = issuer;
        this.assertionSubject = subject;
        this.clientKeys = List.of(issuerKeys);
        this.clientAuthentication = ClientAuthentication.CLIENT_ASSERTION;
    }

    /**
     * Signs a JWT as a platform does for a workload, to authenticate with where
     * {@link #requireClientAssertion a client assertion is required}: with the token
     * endpoint as {@code aud}, a {@code jti} and an {@code iat} of its own.
     * @param issuerKey the key of the platform
     * @param issuer the issuer of the platform
     * @param subject the name of the client at the platform
     * @param expiresAt when the JWT expires
     */
    public String signClientAssertion(RSAKey issuerKey, String issuer, String subject, Instant expiresAt) {
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(issuer)
            .subject(subject)
            .audience(tokenUri())
            .jwtID(UUID.randomUUID().toString())
            .issueTime(new Date())
            .expirationTime(Date.from(expiresAt))
            .build();
        return sign(issuerKey, JOSEObjectType.JWT, claims);
    }

    /**
     * Makes the token endpoint authenticate the client by the certificate of its TLS
     * handshake (RFC 8705, section 2) instead of its secret, and binds the access token
     * to it: stream management and poll requests with the token are answered with 401
     * unless the client presents the certificate there as well (RFC 8705, section 3). For
     * a transmitter that {@link #TestTransmitter(MetadataLocation, SSLContext) serves
     * over TLS}.
     * @param clientCertificate the certificate of the client
     */
    public void requireClientCertificate(X509Certificate clientCertificate) {
        this.clientCertificate = clientCertificate;
        this.clientAuthentication = ClientAuthentication.TLS_CLIENT_AUTH;
    }

    /**
     * Makes the token endpoint authenticate the client by its secret again, the default.
     */
    public void requireClientSecret() {
        this.clientAuthentication = ClientAuthentication.CLIENT_SECRET;
        this.boundCertificate = null;
    }

    /**
     * @return why the transmitter refused clients, in the order of the requests: at the
     * token endpoint, and at the other endpoints for an access token without the
     * certificate it is bound to
     */
    public List<String> clientAuthenticationFailures() {
        return this.clientAuthenticationFailures;
    }

    /**
     * The User-Agent header of the most recent request.
     */
    public String lastUserAgent() {
        return this.lastUserAgent;
    }

    /**
     * Makes the access tokens issued so far invalid: requests with them are answered with
     * 401 and the token endpoint issues another token.
     */
    public void expireAccessTokens() {
        this.validAccessToken = ACCESS_TOKEN + "-" + UUID.randomUUID();
    }

    /**
     * Lets the transmitter create a stream per request. By default it allows one stream
     * per receiver and answers a second create request with {@code 409}, as Keycloak
     * does.
     */
    public void setSeveralStreamsAllowed(boolean severalStreamsAllowed) {
        this.severalStreamsAllowed = severalStreamsAllowed;
    }

    /**
     * Makes the transmitter create streams with the given issuer instead of its own.
     */
    public void setStreamIssuer(String streamIssuer) {
        this.streamIssuer = streamIssuer;
    }

    public String tokenUri() {
        return this.issuer + "/token";
    }

    public String pollUri() {
        return this.issuer + "/poll";
    }

    public int tokenRequests() {
        return this.tokenRequests.get();
    }

    public List<Map<String, Object>> streams() {
        return this.streams;
    }

    /**
     * The {@code Authorization} header the receiver last asked the transmitter to send
     * with a push on the stream; the stream configurations the transmitter returns do not
     * contain it.
     * @return the header, {@code null} if none was set
     */
    public String pushAuthorizationHeader(String streamId) {
        return this.pushAuthorizationHeaders.get(streamId);
    }

    /**
     * Makes the given SET available at the poll endpoint.
     */
    public void queueSet(String set) {
        try {
            queueSet(SignedJWT.parse(set).getJWTClaimsSet().getJWTID(), set);
        }
        catch (java.text.ParseException ex) {
            throw new IllegalArgumentException(ex);
        }
    }

    public void queueSet(String jti, String set) {
        this.queueLock.lock();
        try {
            this.queuedSets.put(jti, set);
            // wakes up a held poll request
            this.setQueued.signalAll();
        }
        finally {
            this.queueLock.unlock();
        }
    }

    /**
     * How long a poll request without {@code returnImmediately: true} is held while no
     * SET is queued. Zero by default: the transmitter then answers at once, as if it did
     * not support long polling.
     */
    public void setLongPollHold(Duration longPollHold) {
        this.longPollHold = (longPollHold != null) ? longPollHold : Duration.ZERO;
    }

    /**
     * @return the number of SETs queued and not yet acknowledged
     */
    public int queuedSetCount() {
        this.queueLock.lock();
        try {
            return this.queuedSets.size();
        }
        finally {
            this.queueLock.unlock();
        }
    }

    /**
     * @return the number of poll requests received
     */
    public int pollRequests() {
        return this.pollRequests.get();
    }

    /**
     * @return the body of the last poll request, empty if none was received
     */
    public Map<String, Object> lastPollRequest() {
        return this.lastPollRequest;
    }

    public List<String> acknowledgedSets() {
        return this.acknowledgedSets;
    }

    public Map<String, Object> reportedErrors() {
        return this.reportedErrors;
    }

    public List<String> verificationRequests() {
        return this.verificationRequests;
    }

    public List<Map<String, Object>> addedSubjects() {
        return this.addedSubjects;
    }

    public List<Map<String, Object>> removedSubjects() {
        return this.removedSubjects;
    }

    /**
     * Forgets streams, queued SETs and what the receiver reported. How the client
     * authenticates stays as it was set.
     */
    public void reset() {
        this.streams.clear();
        this.pushAuthorizationHeaders.clear();
        this.queueLock.lock();
        try {
            this.queuedSets.clear();
            this.setQueued.signalAll();
        }
        finally {
            this.queueLock.unlock();
        }
        this.pollRequests.set(0);
        this.lastPollRequest = Map.of();
        this.longPollHold = Duration.ZERO;
        this.acknowledgedSets.clear();
        this.clientAuthenticationFailures.clear();
        this.reportedErrors.clear();
        this.verificationRequests.clear();
        this.addedSubjects.clear();
        this.removedSubjects.clear();
        this.available = true;
        this.validAccessToken = ACCESS_TOKEN;
        this.streamIssuer = null;
        this.severalStreamsAllowed = false;
    }

    public void publishMetadata(MetadataLocation metadataLocation) {
        String metadata = JSONObjectUtils.toJSONString(Map.of("issuer", this.issuer, "jwks_uri", jwksUri(),
                "configuration_endpoint", this.issuer + "/streams", "status_endpoint", this.issuer + "/streams/status",
                "verification_endpoint", this.issuer + "/verify", "add_subject_endpoint", this.issuer + "/subjects/add",
                "remove_subject_endpoint", this.issuer + "/subjects/remove"));
        switch (metadataLocation) {
            case SSF -> this.documents.put("/.well-known/ssf-configuration/realms/test", metadata);
            case OIDC_STYLE -> this.documents.put("/realms/test/.well-known/ssf-configuration", metadata);
            case NONE -> {
            }
        }
    }

    private enum ClientAuthentication {

        CLIENT_SECRET, PRIVATE_KEY_JWT, CLIENT_ASSERTION, TLS_CLIENT_AUTH

    }

    public enum MetadataLocation {

        SSF, OIDC_STYLE, NONE

    }

    public static RSAKey generateKey(int bits, String keyId) {
        try {
            return new RSAKeyGenerator(bits, true).keyID(keyId).generate();
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    public void publishJwks(RSAKey... keys) {
        publishJwks(List.of(keys));
    }

    /**
     * Publishes keys of any type, for a transmitter that does not sign with RSA.
     */
    public void publishJwks(List<? extends JWK> keys) {
        this.documents.put("/realms/test/jwks", new JWKSet(List.copyOf(keys)).toString(true));
    }

    public String issuer() {
        return this.issuer;
    }

    public String jwksUri() {
        return this.issuer + "/jwks";
    }

    public RSAKey key() {
        return this.key;
    }

    /**
     * Claims of a valid SET with a single event.
     */
    public JWTClaimsSet.Builder setClaims(String eventType, Map<String, Object> subjectId) {
        return setClaims(eventType, subjectId, Map.of("event_timestamp", Instant.now().getEpochSecond()));
    }

    public JWTClaimsSet.Builder setClaims(String eventType, Map<String, Object> subjectId, Map<String, Object> event) {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer(this.issuer)
            .jwtID(UUID.randomUUID().toString())
            .issueTime(new Date())
            .audience(AUDIENCE)
            .claim("events", Map.of(SsfEventTypes.resolve(eventType), event));
        if (subjectId != null) {
            claims.claim("sub_id", subjectId);
        }
        return claims;
    }

    /**
     * A valid, signed SET with a single event.
     */
    public String set(String eventType, Map<String, Object> subjectId) {
        return signSet(setClaims(eventType, subjectId).build());
    }

    public String signSet(JWTClaimsSet claims) {
        return sign(this.key, new JOSEObjectType(SsfDeliveryProtocol.SET_JWT_TYPE), claims);
    }

    /**
     * Signs the claims of a SET given as JSON text, as they are: for a SET no JSON writer
     * produces, with an escaped surrogate that has no pair for instance (RFC 8259,
     * section 8.2), and for tests that do not read the types of Nimbus.
     * @param claimsJson the payload of the SET
     */
    public String signSet(String claimsJson) {
        try {
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                .type(new JOSEObjectType(SsfDeliveryProtocol.SET_JWT_TYPE))
                .keyID(this.key.getKeyID())
                .build();
            JWSObject set = new JWSObject(header, new Payload(claimsJson));
            set.sign(new RSASSASigner(this.key.toPrivateKey()));
            return set.serialize();
        }
        catch (JOSEException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public String accessToken(String subject, String sessionId, Instant issuedAt) {
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(this.issuer)
            .subject(subject)
            .claim("sid", sessionId)
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(Instant.now().plusSeconds(300)))
            .build();
        return sign(this.key, JOSEObjectType.JWT, claims);
    }

    public static String sign(RSAKey key, JOSEObjectType type, JWTClaimsSet claims) {
        return sign(key, JWSAlgorithm.RS256, type, claims);
    }

    public static String sign(RSAKey key, JWSAlgorithm algorithm, JOSEObjectType type, JWTClaimsSet claims) {
        try {
            JWSHeader header = new JWSHeader.Builder(algorithm).type(type).keyID(key.getKeyID()).build();
            SignedJWT jwt = new SignedJWT(header, claims);
            // allow weak keys, tests need to sign with keys the receiver has to reject
            jwt.sign(new RSASSASigner(key.toPrivateKey(), true));
            return jwt.serialize();
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Override
    public void close() {
        this.server.stop(0);
    }

}
