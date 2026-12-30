package org.easyssf.transmitter.http;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamRequestException;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.metadata.SseTransmitterMetadataProvider;
import org.easyssf.transmitter.metadata.SsfTransmitterEndpointPaths;
import org.easyssf.transmitter.registry.SsfTransmitterResolver;
import org.easyssf.transmitter.registry.SsfTransmitters;
import org.easyssf.transmitter.stream.SsfTransmitterException;
import org.easyssf.transmitter.stream.SsfTransmitterException.Reason;

import com.nimbusds.jose.util.JSONArrayUtils;
import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * The HTTP endpoints of a transmitter without a web framework: the transmitter metadata
 * (SSF 1.0, section 7.2) and JWK Set, the stream management API (section 8.1) and the
 * poll endpoints (RFC 8936). A framework hands every request below the issuer, and the
 * one for the metadata, to {@link #handle(SsfEndpointRequest)} and writes the response.
 *
 * <p>
 * Everything but the metadata and the JWK Set needs the receiver to authenticate. A
 * request is refused in this order: not authenticated (401), cannot be parsed (400),
 * about a stream the receiver does not have (404).
 */
public class SsfTransmitterEndpoints {

    /**
     * Where the metadata is published; the path of the issuer follows (SSF 1.0, section
     * 7.2).
     */
    public static final String WELL_KNOWN_PATH = "/.well-known/ssf-configuration";

    private static final List<String> ENDPOINTS = List.of(SsfTransmitterEndpointPaths.JWKS_PATH,
            SsfTransmitterEndpointPaths.CONFIGURATION_PATH, SsfTransmitterEndpointPaths.STATUS_PATH,
            SsfTransmitterEndpointPaths.ADD_SUBJECT_PATH, SsfTransmitterEndpointPaths.REMOVE_SUBJECT_PATH,
            SsfTransmitterEndpointPaths.VERIFICATION_PATH);

    private static final String CORS_ALLOW_ORIGIN = "Access-Control-Allow-Origin";

    private static final String CORS_REQUEST_METHOD = "Access-Control-Request-Method";

    /** marks the target of a request for the legacy metadata */
    private static final String SSE_METADATA = "sse-metadata";

    private final SsfTransmitterResolver transmitters;

    private final SsfReceiverAuthenticator authenticator;

    /**
     * The largest request body the endpoints take by default, in bytes.
     */
    public static final int DEFAULT_MAX_REQUEST_SIZE = 256 * 1024;

    private volatile int maxRequestSize = DEFAULT_MAX_REQUEST_SIZE;

    /** whether {@link #setMaxRequestSize(int)} was called */
    private volatile boolean maxRequestSizeSet;

    private volatile boolean corsEnabled = true;

    /** whether {@link #setCorsEnabled(boolean)} said it */
    private volatile boolean corsEnabledSet;

    /**
     * The endpoints of one transmitter.
     */
    public SsfTransmitterEndpoints(SsfTransmitter transmitter, SsfReceiverAuthenticator authenticator) {
        this(SsfTransmitters.of(transmitter), authenticator);
    }

    /**
     * The endpoints of several transmitters, one per tenant: a request goes to the
     * transmitter whose issuer its URL is below.
     * @param transmitters finds the transmitter with an issuer: {@link SsfTransmitters}
     * for transmitters that are known, or the application's own for tenants it looks up
     */
    public SsfTransmitterEndpoints(SsfTransmitterResolver transmitters, SsfReceiverAuthenticator authenticator) {
        SsfAssert.notNull(transmitters, "transmitters must not be null");
        SsfAssert.notNull(authenticator, "authenticator must not be null");
        this.transmitters = transmitters;
        this.authenticator = authenticator;
    }

    /**
     * Sets the largest request body the endpoints take, in bytes;
     * {@value #DEFAULT_MAX_REQUEST_SIZE} by default. A larger one is answered with 413
     * (RFC 9110, section 15.5.14).
     *
     * <p>
     * The body of a request is read by whatever serves HTTP, which is where a body that
     * is too large has to stop being read: it reads one byte more than
     * {@link #getMaxRequestSize()} at most and hands over what it has, and the answer is
     * given here.
     */
    public void setMaxRequestSize(int maxRequestSize) {
        SsfAssert.isTrue(maxRequestSize > 0, "maxRequestSize must be positive");
        this.maxRequestSize = maxRequestSize;
        this.maxRequestSizeSet = true;
    }

    /**
     * Sets the largest request body the endpoints take unless
     * {@link #setMaxRequestSize(int)} said it: for an integration that has the limit in
     * its configuration and finds endpoints an application declared itself, which may
     * have a limit of their own, also one that happens to be the default.
     */
    public void setDefaultMaxRequestSize(int maxRequestSize) {
        SsfAssert.isTrue(maxRequestSize > 0, "maxRequestSize must be positive");
        if (!this.maxRequestSizeSet) {
            this.maxRequestSize = maxRequestSize;
        }
    }

    /**
     * @return the largest request body the endpoints take, in bytes
     */
    public int getMaxRequestSize() {
        return this.maxRequestSize;
    }

    /**
     * Sets whether the metadata and the JWK Set may be read from a page of another origin
     * with Cross-Origin Resource Sharing (Fetch Standard, "CORS protocol"); {@code true}
     * by default. Both are public documents, and OpenID Connect Discovery 1.0, sections 3
     * and 4, and the draft of SSF 1.1, section 7.2, recommend it, so that a client in a
     * browser can read them: they are answered with
     * {@code Access-Control-Allow-Origin: *}, and a preflight request for them is
     * answered. The endpoints a receiver has to authenticate for never permit it,
     * whatever is set here.
     */
    public void setCorsEnabled(boolean corsEnabled) {
        this.corsEnabled = corsEnabled;
        this.corsEnabledSet = true;
    }

    /**
     * Sets whether the metadata and the JWK Set may be read from another origin unless
     * {@link #setCorsEnabled(boolean)} said it, as {@link #setDefaultMaxRequestSize(int)}
     * does for the size of a request.
     */
    public void setDefaultCorsEnabled(boolean corsEnabled) {
        if (!this.corsEnabledSet) {
            this.corsEnabled = corsEnabled;
        }
    }

    /**
     * Whether a request from a page of another origin to the URL is permitted
     * ({@link #setCorsEnabled(boolean)}): it is the metadata or the JWK Set of a
     * transmitter that is known. For whatever serves HTTP and answers preflight requests
     * itself.
     * @param uri the URL as it was called, with its host
     */
    public boolean permitsCrossOrigin(URI uri) {
        SsfAssert.notNull(uri, "uri must not be null");
        if (!this.corsEnabled || uri.getHost() == null || !mayHandle(uri.getRawPath())) {
            return false;
        }
        Target target = resolve(uri);
        return target != null && isPublic(target);
    }

    private static boolean isPublic(Target target) {
        return target.metadata() || SsfTransmitterEndpointPaths.JWKS_PATH.equals(target.endpoint());
    }

    /**
     * @param issuer the issuer of a transmitter
     * @return the path of its metadata document: the well-known path, followed by the
     * path of the issuer (SSF 1.0, section 7.2)
     */
    public static String metadataPath(String issuer) {
        String path = URI.create(issuer).getRawPath();
        return WELL_KNOWN_PATH + ((path != null) ? path : "");
    }

    /**
     * Whether a request to the URL is one for these endpoints: it names an endpoint of a
     * transmitter that is known. For whatever serves HTTP to tell the requests of the
     * transmitters from the ones of the application without knowing the issuers, which
     * may come and go.
     *
     * <p>
     * This asks the {@link SsfTransmitterResolver} for the transmitter, which may look
     * into a database: where a thread must not block, the event loop of a server for
     * instance, ask {@link #mayHandle(String)} there first and this on a thread that may.
     * @param uri the URL as the receiver called it, with its host
     */
    public boolean handles(URI uri) {
        SsfAssert.notNull(uri, "uri must not be null");
        return uri.getHost() != null && mayHandle(uri.getRawPath()) && resolve(uri) != null;
    }

    /**
     * Whether a path has the shape of one of these endpoints, whatever the transmitters
     * are: the well-known path of the metadata (SSF 1.0, section 7.2), a path that ends
     * with one of the endpoints, or a poll endpoint with the identifier of a stream.
     * Nothing is looked up, so this never blocks; a path it accepts is one of an endpoint
     * only if {@link #handles(URI)} says so too.
     * @param path the path of the request as it was sent, not decoded; may be
     * {@code null}
     */
    public static boolean mayHandle(String path) {
        if (path == null) {
            return false;
        }
        for (String wellKnown : List.of(WELL_KNOWN_PATH, SseTransmitterMetadataProvider.WELL_KNOWN_PATH)) {
            if (path.startsWith(wellKnown)) {
                return path.length() == wellKnown.length() || path.charAt(wellKnown.length()) == '/';
            }
        }
        for (String endpoint : ENDPOINTS) {
            if (path.endsWith(endpoint)) {
                return true;
            }
        }
        int stream = path.lastIndexOf('/');
        return stream > 0 && path.substring(0, stream).endsWith(SsfTransmitterEndpointPaths.POLL_PATH);
    }

    private boolean isTooLarge(String body) {
        int max = this.maxRequestSize;
        // a character is one to three bytes of UTF-8, a pair of surrogates four
        if (body == null || body.length() <= max / 3) {
            return false;
        }
        return body.length() > max || body.getBytes(StandardCharsets.UTF_8).length > max;
    }

    /**
     * The transmitter a request is for and the endpoint below its issuer, or the
     * metadata.
     */
    private record Target(
            SsfTransmitter transmitter,
            String endpoint,
            boolean metadata
    ) {
    }

    /**
     * Finds the transmitter a request is for. The URL of an endpoint is the issuer
     * followed by the path of the endpoint, and that of the metadata has the well-known
     * path before the path of the issuer (SSF 1.0, section 7.2), so the issuer can be
     * read off the URL and need not be searched for: one transmitter is asked for,
     * however many there are.
     */
    private Target resolve(URI uri) {
        String path = uri.getRawPath();
        for (String wellKnown : List.of(WELL_KNOWN_PATH, SseTransmitterMetadataProvider.WELL_KNOWN_PATH)) {
            if (!path.startsWith(wellKnown)) {
                continue;
            }
            String issuerPath = path.substring(wellKnown.length());
            if (!issuerPath.isEmpty() && !issuerPath.startsWith("/")) {
                return null;
            }
            // the legacy metadata of a transmitter that speaks the legacy profile only
            boolean legacy = !wellKnown.equals(WELL_KNOWN_PATH);
            return transmitter(uri, issuerPath)
                .filter((transmitter) -> !legacy || transmitter.sseMetadata().isPresent())
                .map((transmitter) -> new Target(transmitter, legacy ? SSE_METADATA : null, true))
                .orElse(null);
        }
        for (String endpoint : ENDPOINTS) {
            // as it was sent: the path of an issuer is compared with what is in front
            // of the endpoint without decoding it, so that two issuers that differ in
            // how a character is written stay two
            if (path.endsWith(endpoint)) {
                String issuerPath = path.substring(0, path.length() - endpoint.length());
                return transmitter(uri, issuerPath).map((transmitter) -> new Target(transmitter, endpoint, false))
                    .orElse(null);
            }
        }
        // a poll endpoint: the identifier of the stream is the last segment
        int stream = path.lastIndexOf('/');
        String poll = SsfTransmitterEndpointPaths.POLL_PATH;
        if (stream > 0 && path.substring(0, stream).endsWith(poll)) {
            String issuerPath = path.substring(0, stream - poll.length());
            String endpoint = path.substring(issuerPath.length());
            return transmitter(uri, issuerPath).map((transmitter) -> new Target(transmitter, endpoint, false))
                .orElse(null);
        }
        return null;
    }

    /**
     * The transmitter whose issuer has the host of the request and the given path. A host
     * is not case-sensitive and is tried in lower case; the port of https may be named in
     * the URL or left out, and the issuer is tried without it first.
     */
    private Optional<SsfTransmitter> transmitter(URI uri, String issuerPath) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        Optional<SsfTransmitter> transmitter = transmitter("https", 443, host, uri.getPort(), issuerPath);
        if (transmitter.isEmpty() && SsfUris.isLoopback(uri)) {
            // a transmitter on the machine of a developer, the one issuer without TLS
            return transmitter("http", 80, host, uri.getPort(), issuerPath);
        }
        return transmitter;
    }

    private Optional<SsfTransmitter> transmitter(String scheme, int defaultPort, String host, int port,
            String issuerPath) {
        String origin = scheme + "://" + host;
        if (port >= 0 && port != defaultPort) {
            return this.transmitters.resolve(origin + ":" + port + issuerPath);
        }
        return this.transmitters.resolve(origin + issuerPath)
            .or(() -> this.transmitters.resolve(origin + ":" + defaultPort + issuerPath));
    }

    public SsfEndpointResponse handle(SsfEndpointRequest request) {
        SsfAssert.notNull(request, "request must not be null");
        Target target = resolve(request.uri());
        if (target == null) {
            return error(404, "not_found", "There is no such endpoint");
        }
        SsfTransmitter transmitter = target.transmitter();
        if (!target.metadata() && !transmitter.getSettings().subjectManagementEnabled()
                && (target.endpoint().equals(SsfTransmitterEndpointPaths.ADD_SUBJECT_PATH)
                        || target.endpoint().equals(SsfTransmitterEndpointPaths.REMOVE_SUBJECT_PATH))) {
            // not there, as the metadata says, whoever asks and whatever is sent: before
            // the request is looked at, as for any other path that is no endpoint
            return error(404, "not_found", "There is no such endpoint");
        }
        if (isTooLarge(request.body())) {
            return SsfEndpointResponse.empty(413);
        }
        if (target.metadata()) {
            return publicDocument(request, () -> json(200, SSE_METADATA.equals(target.endpoint())
                    ? transmitter.sseMetadata().orElseThrow() : transmitter.metadata().claims()));
        }
        String endpoint = target.endpoint();
        if (endpoint.equals(SsfTransmitterEndpointPaths.JWKS_PATH)) {
            return publicDocument(request, () -> json(200, transmitter.jwkSet()));
        }
        boolean poll = endpoint.startsWith(SsfTransmitterEndpointPaths.POLL_PATH + "/");
        // RFC 6750, section 2.3: a token in the query is not looked at
        SsfReceiverAuthenticator.Result authentication = this.authenticator
            .authenticate(SsfAuthenticationRequest.builder(transmitter.getIssuer())
                .method(request.method())
                .uri(request.uri())
                .headers(request.headers())
                .clientCertificate(request.clientCertificate())
                .build());
        if (!authentication.isAuthenticated()) {
            return unauthorized(authentication.refused());
        }
        if (!authentication.allows(requiredAccess(endpoint, poll, request.method()))) {
            return forbidden();
        }
        String receiver = authentication.receiver();
        try {
            if (poll) {
                return poll(transmitter, receiver,
                        endpoint.substring(SsfTransmitterEndpointPaths.POLL_PATH.length() + 1), request);
            }
            return switch (endpoint) {
                case SsfTransmitterEndpointPaths.CONFIGURATION_PATH -> configuration(transmitter, receiver, request);
                case SsfTransmitterEndpointPaths.STATUS_PATH -> status(transmitter, receiver, request);
                case SsfTransmitterEndpointPaths.ADD_SUBJECT_PATH -> subject(transmitter, receiver, request, true);
                case SsfTransmitterEndpointPaths.REMOVE_SUBJECT_PATH -> subject(transmitter, receiver, request, false);
                default -> verification(transmitter, receiver, request);
            };
        }
        catch (SsfStreamRequestException ex) {
            return error(400, "invalid_request", ex.getMessage());
        }
        catch (SsfTransmitterException ex) {
            SsfEndpointResponse response = error(ex.getReason().status(),
                    ex.getReason().name().toLowerCase(Locale.ROOT), ex.getMessage());
            if (ex.getRetryAfter() == null) {
                return response;
            }
            // RFC 9110, section 10.2.3: whole seconds, and not sooner than it is true
            Map<String, String> headers = new LinkedHashMap<>(response.headers());
            headers.put("Retry-After", String.valueOf(Math.max(1, ex.getRetryAfter().plusMillis(999).toSeconds())));
            return new SsfEndpointResponse(response.status(), headers, response.body());
        }
    }

    private static SsfEndpointResponse configuration(SsfTransmitter transmitter, String receiver,
            SsfEndpointRequest request) {
        String streamId = request.query().get("stream_id");
        switch (request.method()) {
            case "GET" -> {
                if (streamId != null) {
                    return json(200, transmitter.streamReaderService().getStream(receiver, streamId).claims());
                }
                // SSF 1.0, section 8.1.1.2: without a stream_id all streams of the
                // receiver,
                // an empty array if it has none
                return new SsfEndpointResponse(200, jsonHeaders(),
                        JSONArrayUtils.toJSONString(transmitter.streamReaderService()
                            .getStreams(receiver)
                            .stream()
                            .map(SsfStreamConfiguration::claims)
                            .toList()));
            }
            case "POST" -> {
                return json(201,
                        transmitter.streamManagementService()
                            .createStream(receiver, SsfStreamRequest.parse(parse(request)))
                            .claims());
            }
            case "PATCH" -> {
                Map<String, Object> body = parse(request);
                return json(200,
                        transmitter.streamManagementService()
                            .updateStream(receiver, existing(transmitter, receiver, body), SsfStreamRequest.parse(body))
                            .claims());
            }
            case "PUT" -> {
                Map<String, Object> body = parse(request);
                return json(200,
                        transmitter.streamManagementService()
                            .replaceStream(receiver, existing(transmitter, receiver, body),
                                    SsfStreamRequest.parse(body))
                            .claims());
            }
            case "DELETE" -> {
                transmitter.streamManagementService().deleteStream(receiver, streamId);
                return SsfEndpointResponse.empty(204);
            }
            default -> {
                return methodNotAllowed("GET, POST, PATCH, PUT, DELETE");
            }
        }
    }

    /**
     * SSF 1.0, sections 8.1.1.3 and 8.1.1.4: an update or replace names its stream in the
     * body, and what the transmitter supplied may come back with it, but has to match.
     * @return the identifier of the stream
     */
    private static String existing(SsfTransmitter transmitter, String receiver, Map<String, Object> body) {
        String streamId = string(body, "stream_id");
        String mismatch = transmitter.streamReaderService()
            .getStream(receiver, streamId)
            .mismatchOfTransmitterSupplied(body);
        if (mismatch != null) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, mismatch + " does not match");
        }
        return streamId;
    }

    private static SsfEndpointResponse status(SsfTransmitter transmitter, String receiver, SsfEndpointRequest request) {
        switch (request.method()) {
            case "GET" -> {
                return json(200,
                        transmitter.streamReaderService()
                            .getStatus(receiver, request.query().get("stream_id"))
                            .claims());
            }
            case "POST" -> {
                Map<String, Object> body = parse(request);
                return json(200,
                        transmitter.streamManagementService()
                            .updateStatus(receiver, string(body, "stream_id"), string(body, "status"),
                                    string(body, "reason"))
                            .claims());
            }
            default -> {
                return methodNotAllowed("GET, POST");
            }
        }
    }

    private static SsfEndpointResponse subject(SsfTransmitter transmitter, String receiver, SsfEndpointRequest request,
            boolean add) {
        if (!"POST".equals(request.method())) {
            return methodNotAllowed("POST");
        }
        Map<String, Object> body = parse(request);
        if (!(body.get("subject") instanceof Map<?, ?> subject)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "subject must be an object");
        }
        if (add) {
            // SSF 1.0, section 8.1.3.2: 200 for an added subject
            transmitter.streamManagementService().addSubject(receiver, string(body, "stream_id"), asMap(subject));
            return SsfEndpointResponse.empty(200);
        }
        // SSF 1.0, section 8.1.3.3: 204 for a removed subject
        transmitter.streamManagementService().removeSubject(receiver, string(body, "stream_id"), asMap(subject));
        return SsfEndpointResponse.empty(204);
    }

    private static SsfEndpointResponse verification(SsfTransmitter transmitter, String receiver,
            SsfEndpointRequest request) {
        if (!"POST".equals(request.method())) {
            return methodNotAllowed("POST");
        }
        Map<String, Object> body = parse(request);
        transmitter.streamManagementService()
            .requestVerification(receiver, string(body, "stream_id"), string(body, "state"));
        // SSF 1.0, section 8.1.4.2
        return SsfEndpointResponse.empty(204);
    }

    private static SsfEndpointResponse poll(SsfTransmitter transmitter, String receiver, String streamId,
            SsfEndpointRequest request) {
        if (!"POST".equals(request.method())) {
            return methodNotAllowed("POST");
        }
        return json(200, transmitter.pollService().poll(receiver, streamId, parse(request)));
    }

    /**
     * The metadata or the JWK Set, which anyone may read, also a page of another origin
     * unless {@link #setCorsEnabled(boolean)} says otherwise: the response permits every
     * origin, as it is the same for all and no credentials are involved, and a preflight
     * request (Fetch Standard, "CORS-preflight request": {@code OPTIONS} with
     * {@code Origin} and {@code Access-Control-Request-Method}) is answered for
     * {@code GET}, with the headers it asks for.
     */
    private SsfEndpointResponse publicDocument(SsfEndpointRequest request, Supplier<SsfEndpointResponse> document) {
        if (!this.corsEnabled) {
            return get(request, document);
        }
        if ("OPTIONS".equals(request.method()) && request.headers().get("Origin") != null
                && request.headers().get(CORS_REQUEST_METHOD) != null) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put(CORS_ALLOW_ORIGIN, "*");
            headers.put("Access-Control-Allow-Methods", "GET");
            String requested = request.headers().get("Access-Control-Request-Headers");
            if (requested != null) {
                headers.put("Access-Control-Allow-Headers", requested);
                headers.put("Vary", "Access-Control-Request-Headers");
            }
            headers.put("Access-Control-Max-Age", "86400");
            return new SsfEndpointResponse(204, headers, null);
        }
        SsfEndpointResponse response = get(request, document);
        Map<String, String> headers = new LinkedHashMap<>(response.headers());
        headers.put(CORS_ALLOW_ORIGIN, "*");
        return new SsfEndpointResponse(response.status(), headers, response.body());
    }

    private static SsfEndpointResponse get(SsfEndpointRequest request, Supplier<SsfEndpointResponse> response) {
        return "GET".equals(request.method()) ? response.get() : methodNotAllowed("GET");
    }

    private static Map<String, Object> parse(SsfEndpointRequest request) {
        if (request.body() == null || request.body().isBlank()) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "The request has no body");
        }
        try {
            return JSONObjectUtils.parse(request.body());
        }
        catch (ParseException ex) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "The request body is not a JSON object");
        }
    }

    private static String string(Map<String, Object> body, String name) {
        Object value = body.get(name);
        if (value != null && !(value instanceof String)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, name + " must be a string");
        }
        return (String) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static Map<String, String> jsonHeaders() {
        return SsfEndpointResponse.json(200, null).headers();
    }

    private static SsfEndpointResponse json(int status, Map<String, Object> body) {
        return SsfEndpointResponse.json(status, JSONObjectUtils.toJSONString(body));
    }

    private static SsfEndpointResponse error(int status, String code, String description) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put(SsfDeliveryProtocol.ERR, code);
        error.put(SsfDeliveryProtocol.DESCRIPTION, description);
        return json(status, error);
    }

    private static SsfEndpointResponse methodNotAllowed(String allowed) {
        return new SsfEndpointResponse(405, Map.of("Allow", allowed), null);
    }

    /**
     * What a receiver needs for a request (CAEP Interoperability Profile 1.0, section
     * 2.7): reading the configuration and the status of a stream is {@code ssf.read},
     * everything that changes something is {@code ssf.manage}. The profile does not name
     * the poll endpoint; getting the events of its stream is what a receiver that may
     * read is there for.
     */
    private static SsfReceiverAccess requiredAccess(String endpoint, boolean poll, String method) {
        if (poll) {
            return SsfReceiverAccess.READ;
        }
        boolean reads = "GET".equals(method) && (endpoint.equals(SsfTransmitterEndpointPaths.CONFIGURATION_PATH)
                || endpoint.equals(SsfTransmitterEndpointPaths.STATUS_PATH));
        return reads ? SsfReceiverAccess.READ : SsfReceiverAccess.MANAGE;
    }

    /**
     * RFC 6750, section 3.1: the credentials are good, but not for this request.
     */
    private static SsfEndpointResponse forbidden() {
        return new SsfEndpointResponse(403, Map.of("WWW-Authenticate", "Bearer error=\"insufficient_scope\""), null);
    }

    /**
     * RFC 6750, section 3: a request without credentials gets a bare challenge, one with
     * credentials that are not accepted the error code {@code invalid_token}.
     */
    private static SsfEndpointResponse unauthorized(boolean invalidToken) {
        return new SsfEndpointResponse(401,
                Map.of("WWW-Authenticate", invalidToken ? "Bearer error=\"invalid_token\"" : "Bearer"), null);
    }

}
