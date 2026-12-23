package org.easyssf.transmitter.http;

import java.net.URI;
import java.text.ParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamRequestException;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.SsfTransmitterException;
import org.easyssf.transmitter.SsfTransmitterException.Reason;
import org.easyssf.transmitter.SsfTransmitters;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.metadata.SsfTransmitterEndpointPaths;
import org.easyssf.transmitter.registry.SsfTransmitterResolver;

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

    private final SsfTransmitterResolver transmitters;

    private final SsfReceiverAuthenticator authenticator;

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
     * @param issuer the issuer of a transmitter
     * @return the path of its metadata document: the well-known path, followed by the
     * path of the issuer (SSF 1.0, section 7.2)
     */
    public static String metadataPath(String issuer) {
        String path = URI.create(issuer).getRawPath();
        return WELL_KNOWN_PATH + ((path != null) ? path : "");
    }

    /**
     * The transmitter a request is for and the endpoint below its issuer, or the
     * metadata.
     */
    private record Target(SsfTransmitter transmitter, String endpoint, boolean metadata) {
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
        if (path.startsWith(WELL_KNOWN_PATH)) {
            String issuerPath = path.substring(WELL_KNOWN_PATH.length());
            if (!issuerPath.isEmpty() && !issuerPath.startsWith("/")) {
                return null;
            }
            return transmitter(uri, issuerPath).map((transmitter) -> new Target(transmitter, null, true)).orElse(null);
        }
        for (String endpoint : ENDPOINTS) {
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
        if (uri.getPort() >= 0 && uri.getPort() != 443) {
            return this.transmitters.resolve("https://" + host + ":" + uri.getPort() + issuerPath);
        }
        return this.transmitters.resolve("https://" + host + issuerPath)
            .or(() -> this.transmitters.resolve("https://" + host + ":443" + issuerPath));
    }

    public SsfEndpointResponse handle(SsfEndpointRequest request) {
        SsfAssert.notNull(request, "request must not be null");
        Target target = resolve(request.uri());
        if (target == null) {
            return error(404, "not_found", "There is no such endpoint");
        }
        SsfTransmitter transmitter = target.transmitter();
        if (target.metadata()) {
            return get(request, () -> json(200, transmitter.metadata().claims()));
        }
        String endpoint = target.endpoint();
        if (endpoint.equals(SsfTransmitterEndpointPaths.JWKS_PATH)) {
            return get(request, () -> json(200, transmitter.jwkSet()));
        }
        boolean poll = endpoint.startsWith(SsfTransmitterEndpointPaths.POLL_PATH + "/");
        // RFC 6750, section 2.3: a token in the query is not looked at
        SsfReceiverAuthenticator.Result authentication = this.authenticator.authenticate(transmitter.getIssuer(),
                request.authorization());
        if (!authentication.isAuthenticated()) {
            return unauthorized(authentication.refused());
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
            return error(ex.getReason().status(), ex.getReason().name().toLowerCase(Locale.ROOT), ex.getMessage());
        }
    }

    private static SsfEndpointResponse configuration(SsfTransmitter transmitter, String receiver,
            SsfEndpointRequest request) {
        String streamId = request.query().get("stream_id");
        switch (request.method()) {
            case "GET" -> {
                if (streamId != null) {
                    return json(200, transmitter.streamService().getStream(receiver, streamId).claims());
                }
                // SSF 1.0, section 8.1.1.2: without a stream_id all streams of the
                // receiver,
                // an empty array if it has none
                return new SsfEndpointResponse(200, jsonHeaders(),
                        JSONArrayUtils.toJSONString(transmitter.streamService()
                            .getStreams(receiver)
                            .stream()
                            .map(SsfStreamConfiguration::claims)
                            .toList()));
            }
            case "POST" -> {
                return json(201,
                        transmitter.streamService()
                            .createStream(receiver, SsfStreamRequest.parse(parse(request)))
                            .claims());
            }
            case "PATCH" -> {
                Map<String, Object> body = parse(request);
                return json(200,
                        transmitter.streamService()
                            .updateStream(receiver, existing(transmitter, receiver, body), SsfStreamRequest.parse(body))
                            .claims());
            }
            case "PUT" -> {
                Map<String, Object> body = parse(request);
                return json(200,
                        transmitter.streamService()
                            .replaceStream(receiver, existing(transmitter, receiver, body),
                                    SsfStreamRequest.parse(body))
                            .claims());
            }
            case "DELETE" -> {
                transmitter.streamService().deleteStream(receiver, streamId);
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
        String mismatch = transmitter.streamService().getStream(receiver, streamId).mismatchOfTransmitterSupplied(body);
        if (mismatch != null) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, mismatch + " does not match");
        }
        return streamId;
    }

    private static SsfEndpointResponse status(SsfTransmitter transmitter, String receiver, SsfEndpointRequest request) {
        switch (request.method()) {
            case "GET" -> {
                return json(200,
                        claims(transmitter.streamService().getStatus(receiver, request.query().get("stream_id"))));
            }
            case "POST" -> {
                Map<String, Object> body = parse(request);
                return json(200,
                        claims(transmitter.streamService()
                            .updateStatus(receiver, string(body, "stream_id"), string(body, "status"),
                                    string(body, "reason"))));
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
            transmitter.streamService().addSubject(receiver, string(body, "stream_id"), asMap(subject));
            return SsfEndpointResponse.empty(200);
        }
        // SSF 1.0, section 8.1.3.3: 204 for a removed subject
        transmitter.streamService().removeSubject(receiver, string(body, "stream_id"), asMap(subject));
        return SsfEndpointResponse.empty(204);
    }

    private static SsfEndpointResponse verification(SsfTransmitter transmitter, String receiver,
            SsfEndpointRequest request) {
        if (!"POST".equals(request.method())) {
            return methodNotAllowed("POST");
        }
        Map<String, Object> body = parse(request);
        transmitter.streamService().requestVerification(receiver, string(body, "stream_id"), string(body, "state"));
        // SSF 1.0, section 8.1.4.2
        return SsfEndpointResponse.empty(204);
    }

    private static SsfEndpointResponse poll(SsfTransmitter transmitter, String receiver, String streamId,
            SsfEndpointRequest request) {
        if (!"POST".equals(request.method())) {
            return methodNotAllowed("POST");
        }
        return json(200, transmitter.poll(receiver, streamId, parse(request)));
    }

    private static SsfEndpointResponse get(SsfEndpointRequest request, Supplier<SsfEndpointResponse> response) {
        return "GET".equals(request.method()) ? response.get() : methodNotAllowed("GET");
    }

    private static Map<String, Object> claims(SsfStreamStatus status) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("stream_id", status.streamId());
        claims.put("status", status.status());
        if (status.reason() != null) {
            claims.put("reason", status.reason());
        }
        return claims;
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
        error.put("err", code);
        error.put("description", description);
        return json(status, error);
    }

    private static SsfEndpointResponse methodNotAllowed(String allowed) {
        return new SsfEndpointResponse(405, Map.of("Allow", allowed), null);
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
