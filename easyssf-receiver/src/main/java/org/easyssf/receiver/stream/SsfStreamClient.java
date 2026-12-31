package org.easyssf.receiver.stream;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.receiver.transmitter.SsfTransmitterMetadataResolver;
import org.easyssf.receiver.transmitter.SsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;

import com.nimbusds.jose.util.JSONArrayUtils;
import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Client for the stream management API of the transmitter (SSF 1.0, section 8.1). The
 * endpoints are discovered from the transmitter metadata. Every stream configuration the
 * transmitter returns is checked to carry the issuer of the metadata before it is
 * accepted (section 8.1.1): the SETs of a stream with another issuer would not verify.
 */
public class SsfStreamClient {

    private static final List<String> ERROR_CODE_MEMBERS = List.of(SsfDeliveryProtocol.ERR, "error");

    private final SsfHttpClient httpClient;

    private final SsfTransmitterTokenProvider tokenProvider;

    private final SsfTransmitterMetadataResolver metadataResolver;

    /**
     * @param httpClient used to call the transmitter
     * @param tokenProvider provides the access token to authenticate with
     * @param metadataResolver resolves the endpoints of the transmitter
     */
    public SsfStreamClient(SsfHttpClient httpClient, SsfTransmitterTokenProvider tokenProvider,
            SsfTransmitterMetadataResolver metadataResolver) {
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        SsfAssert.notNull(tokenProvider, "tokenProvider must not be null");
        SsfAssert.notNull(metadataResolver, "metadataResolver must not be null");
        this.httpClient = httpClient;
        this.tokenProvider = tokenProvider;
        this.metadataResolver = metadataResolver;
    }

    /**
     * The streams of this receiver.
     * @throws SsfStreamIssuerMismatchException if a stream has another issuer than the
     * transmitter
     */
    @SuppressWarnings("unchecked")
    public List<SsfStreamConfiguration> getStreams() {
        String body = exchange("GET", configurationEndpoint(), null);
        List<SsfStreamConfiguration> streams = new ArrayList<>();
        if (body == null || body.isBlank()) {
            return streams;
        }
        try {
            if (body.stripLeading().startsWith("[")) {
                for (Object stream : JSONArrayUtils.parse(body)) {
                    if (stream instanceof Map<?, ?> claims) {
                        streams.add(SsfStreamConfiguration.from((Map<String, Object>) claims));
                    }
                }
            }
            else {
                streams.add(SsfStreamConfiguration.from(JSONObjectUtils.parse(body)));
            }
        }
        catch (java.text.ParseException ex) {
            throw new SsfStreamException("The transmitter returned an invalid list of streams", 0, ex);
        }
        streams.forEach(this::checkIssuer);
        return streams;
    }

    /**
     * @throws SsfStreamIssuerMismatchException if the stream has another issuer than the
     * transmitter
     */
    public SsfStreamConfiguration getStream(String streamId) {
        return checkIssuer(SsfStreamConfiguration
            .from(parse(exchange("GET", withStreamId(configurationEndpoint(), streamId), null))));
    }

    /**
     * Creates a stream.
     * @throws SsfStreamIssuerMismatchException if the transmitter created the stream with
     * another issuer than its own, the stream must not be used then
     * @param stream what the receiver supplies for the stream
     * @see SsfStreamRequest#push
     * @see SsfStreamRequest#poll
     */
    public SsfStreamConfiguration createStream(SsfStreamRequest stream) {
        return checkIssuer(
                SsfStreamConfiguration.from(parse(exchange("POST", configurationEndpoint(), stream.claims()))));
    }

    /**
     * Creates a stream.
     * @param stream what the receiver supplies for the stream; all its members are sent
     * as they are, also ones this library does not know
     * @deprecated use {@link #createStream(SsfStreamRequest)}; kept for code written for
     * 0.9.0 and removed in a release after 0.10.0
     */
    @Deprecated(since = "0.10.0", forRemoval = true)
    public SsfStreamConfiguration createStream(SsfStreamConfiguration stream) {
        return checkIssuer(
                SsfStreamConfiguration.from(parse(exchange("POST", configurationEndpoint(), stream.claims()))));
    }

    /**
     * Updates the given members of a stream, the others are left as they are.
     * @param changes the members to change, sent as they are
     * @deprecated use {@link #updateStream(String, SsfStreamRequest)}; kept for code
     * written for 0.9.0 and removed in a release after 0.10.0
     */
    @Deprecated(since = "0.10.0", forRemoval = true)
    public SsfStreamConfiguration updateStream(String streamId, Map<String, Object> changes) {
        return checkIssuer(SsfStreamConfiguration
            .from(parse(exchange("PATCH", configurationEndpoint(), withStreamId(changes, streamId)))));
    }

    /**
     * Replaces what the receiver supplied for a stream: what is not named is removed.
     * @param stream the stream as it is to be; all its members are sent as they are, also
     * ones this library does not know
     * @deprecated use {@link #replaceStream(String, SsfStreamRequest)}; kept for code
     * written for 0.9.0 and removed in a release after 0.10.0
     */
    @Deprecated(since = "0.10.0", forRemoval = true)
    public SsfStreamConfiguration replaceStream(String streamId, SsfStreamConfiguration stream) {
        return checkIssuer(SsfStreamConfiguration
            .from(parse(exchange("PUT", configurationEndpoint(), withStreamId(stream.claims(), streamId)))));
    }

    /**
     * Updates the given members of a stream, the others are left as they are.
     * @param changes the members to change: what the request does not name stays
     * @throws SsfStreamIssuerMismatchException if the stream has another issuer than the
     * transmitter
     */
    public SsfStreamConfiguration updateStream(String streamId, SsfStreamRequest changes) {
        return checkIssuer(SsfStreamConfiguration
            .from(parse(exchange("PATCH", configurationEndpoint(), withStreamId(changes.claims(), streamId)))));
    }

    /**
     * Replaces what the receiver supplied for a stream: what the request does not name is
     * removed.
     * @throws SsfStreamIssuerMismatchException if the stream has another issuer than the
     * transmitter
     */
    public SsfStreamConfiguration replaceStream(String streamId, SsfStreamRequest stream) {
        return checkIssuer(SsfStreamConfiguration
            .from(parse(exchange("PUT", configurationEndpoint(), withStreamId(stream.claims(), streamId)))));
    }

    /**
     * A stream belongs to the transmitter the metadata was obtained from (SSF 1.0,
     * section 8.1.1, {@code iss}); SETs of a stream with another issuer would not verify
     * against that transmitter's keys and issuer, so such a stream is refused wherever it
     * comes from.
     */
    private SsfStreamConfiguration checkIssuer(SsfStreamConfiguration stream) {
        String issuer = this.metadataResolver.resolve().issuer();
        if (!issuer.equals(stream.issuer())) {
            throw new SsfStreamIssuerMismatchException(issuer, stream);
        }
        return stream;
    }

    public void deleteStream(String streamId) {
        exchange("DELETE", withStreamId(configurationEndpoint(), streamId), null);
    }

    public SsfStreamStatus getStatus(String streamId) {
        return toStatus(parse(exchange("GET", withStreamId(statusEndpoint(), streamId), null)));
    }

    /**
     * Enables, pauses or disables a stream.
     * @param status one of {@link SsfStreamStatus#ENABLED},
     * {@link SsfStreamStatus#PAUSED} and {@link SsfStreamStatus#DISABLED}
     * @param reason why the status is changed, may be {@code null}
     */
    public SsfStreamStatus updateStatus(String streamId, String status, String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        if (reason != null) {
            body.put("reason", reason);
        }
        return toStatus(parse(exchange("POST", statusEndpoint(), withStreamId(body, streamId))));
    }

    /**
     * Asks the transmitter to send events about the given subject.
     * @param subject a subject identifier, for example
     * {@code Map.of("format", "email", "email", "user@example.com")}
     * @param verified whether the receiver has verified the subject
     */
    public void addSubject(String streamId, Map<String, Object> subject, boolean verified) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("subject", subject);
        body.put("verified", verified);
        exchange("POST", endpoint(SsfTransmitterMetadata::addSubjectEndpoint, "add_subject_endpoint"),
                withStreamId(body, streamId));
    }

    /**
     * Asks the transmitter to no longer send events about the given subject.
     */
    public void removeSubject(String streamId, Map<String, Object> subject) {
        exchange("POST", endpoint(SsfTransmitterMetadata::removeSubjectEndpoint, "remove_subject_endpoint"),
                withStreamId(Map.of("subject", subject), streamId));
    }

    /**
     * Asks the transmitter to send a verification event on the stream.
     * @param state echoed in the verification event, may be {@code null}
     */
    public void requestVerification(String streamId, String state) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (state != null) {
            body.put("state", state);
        }
        exchange("POST", endpoint(SsfTransmitterMetadata::verificationEndpoint, "verification_endpoint"),
                withStreamId(body, streamId));
    }

    private URI configurationEndpoint() {
        return endpoint(SsfTransmitterMetadata::configurationEndpoint, "configuration_endpoint");
    }

    private URI statusEndpoint() {
        return endpoint(SsfTransmitterMetadata::statusEndpoint, "status_endpoint");
    }

    private URI endpoint(Function<SsfTransmitterMetadata, URI> endpoint, String name) {
        SsfTransmitterMetadata metadata;
        try {
            metadata = this.metadataResolver.resolve();
        }
        catch (SsfTransmitterUnavailableException ex) {
            throw new SsfStreamException(ex.getMessage(), 0, ex);
        }
        URI uri = endpoint.apply(metadata);
        if (uri == null) {
            throw new SsfStreamException("The SSF transmitter metadata has no " + name, 0, null);
        }
        return uri;
    }

    /**
     * The access token of the provider, which may be one of the application: what it
     * throws is said here, see
     * {@link SsfTransmitterTokenProvider#reasonOf(SsfTransmitterTokenProvider, RuntimeException)}.
     * @param invalidatePrevious whether the token the provider gave last is invalidated
     * first, as the transmitter refused it (HTTP 401)
     */
    private String accessToken(String method, boolean invalidatePrevious) {
        try {
            if (invalidatePrevious) {
                this.tokenProvider.invalidate();
            }
            return this.tokenProvider.getAccessToken();
        }
        catch (RuntimeException ex) {
            throw new SsfStreamException("Stream management request (" + method + ") failed: "
                    + SsfTransmitterTokenProvider.reasonOf(this.tokenProvider, ex), 0, ex);
        }
    }

    private String exchange(String method, URI uri, Map<String, Object> body) {
        SsfHttpResponse response;
        try {
            String accessToken = accessToken(method, false);
            response = send(method, uri, body, accessToken);
            if (response.status() == 401) {
                // the access token expired or was revoked: try once more with a new one.
                // A provider that has no other token, a configured one for example, is
                // not asked the same question twice
                String newAccessToken = accessToken(method, true);
                if (!Objects.equals(accessToken, newAccessToken)) {
                    response = send(method, uri, body, newAccessToken);
                }
            }
        }
        catch (IOException | SsfTransmitterUnavailableException ex) {
            throw new SsfStreamException("Stream management request (" + method + ") failed: " + SsfUris.reasonOf(ex),
                    0, ex);
        }
        if (!response.isSuccessful()) {
            throw new SsfStreamException("Stream management request (" + method + ") failed with status "
                    + response.status() + errorOf(response.body()), response.status(), null);
        }
        return response.body();
    }

    /**
     * What the transmitter says about a failed call, for the message of the exception,
     * which is logged and shown by health checks: its error code and nothing else (SSF
     * 1.0 leaves the body of an error response open, transmitters answer with {@code err}
     * or with the {@code error} of OAuth 2.0), if it is one easyssf knows, see
     * {@link SsfDeliveryProtocol#knownErrorCode(Object)}: a transmitter may put anything
     * where a code belongs, the {@code authorization_header} it was sent for instance.
     * The description is text of the transmitter, which may quote the request with the
     * {@code authorization_header} of the push endpoint, or a URL with a token in its
     * query, and what such a text holds cannot be told for certain: it is not part of the
     * message, and is logged nowhere.
     */
    private static String errorOf(String responseBody) {
        Map<String, Object> error = errorDocument(responseBody);
        for (String member : ERROR_CODE_MEMBERS) {
            String code = SsfDeliveryProtocol.knownErrorCode(error.get(member));
            if (code != null) {
                return ": " + code;
            }
        }
        return "";
    }

    private static Map<String, Object> errorDocument(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return Map.of();
        }
        try {
            return JSONObjectUtils.parse(responseBody);
        }
        catch (Exception ex) {
            return Map.of();
        }
    }

    private SsfHttpResponse send(String method, URI uri, Map<String, Object> body, String accessToken)
            throws IOException {
        SsfHttpRequest request = SsfHttpRequest.of(method, uri)
            .withHeader("Accept", "application/json")
            .withBearerToken(accessToken);
        if (body != null) {
            request = request.withJsonBody(JSONObjectUtils.toJSONString(body));
        }
        return this.httpClient.send(request);
    }

    private static Map<String, Object> parse(String body) {
        try {
            return JSONObjectUtils.parse(body);
        }
        catch (Exception ex) {
            throw new SsfStreamException("The transmitter returned an invalid response", 0, ex);
        }
    }

    private static SsfStreamStatus toStatus(Map<String, Object> claims) {
        return SsfStreamStatus.from(claims);
    }

    private static URI withStreamId(URI endpoint, String streamId) {
        SsfAssert.hasText(streamId, "streamId must not be empty");
        String separator = (endpoint.getRawQuery() != null) ? "&" : "?";
        return URI.create(endpoint + separator + "stream_id=" + URLEncoder.encode(streamId, StandardCharsets.UTF_8));
    }

    private static Map<String, Object> withStreamId(Map<String, Object> body, String streamId) {
        SsfAssert.hasText(streamId, "streamId must not be empty");
        Map<String, Object> withStreamId = new LinkedHashMap<>();
        withStreamId.put("stream_id", streamId);
        withStreamId.putAll(body);
        return withStreamId;
    }

}
