package org.easyssf.transmitter;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfVersion;
import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfGenericEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.core.risc.SsfRiscEvent;
import org.easyssf.core.scim.SsfScimEvent;
import org.easyssf.core.scim.SsfScimOperation;
import org.easyssf.core.scim.SsfScimSubject;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfEndpointResponse;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.lock.SsfTransmitterLock;
import org.easyssf.transmitter.metadata.SsfTransmitterEndpointPaths;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfSubjectMatcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONArrayUtils;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * The stream management API and the poll endpoint, without HTTP.
 */
class SsfTransmitterEndpointsTests {

    private static final String ISSUER = "https://transmitter.example/tenants/one";

    private static final String BEARER = "Bearer token";

    private static final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private SsfTransmitter transmitter;

    private SsfTransmitterEndpoints endpoints;

    @BeforeEach
    void setUp() {
        use(SsfTransmitterSettings.builder(ISSUER).build());
    }

    /**
     * A transmitter with the settings, in place of the one there is: a transmitter does
     * not change its settings while it runs.
     */
    private void use(SsfTransmitterSettings settings) {
        use(settings, SsfSubjectMatcher.EXACT);
    }

    private void use(SsfTransmitterSettings settings, SsfSubjectMatcher subjectMatcher) {
        close();
        this.transmitter = SsfTransmitter.builder(settings, signer).subjectMatcher(subjectMatcher).build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
    }

    @AfterEach
    void close() {
        if (this.transmitter != null) {
            this.transmitter.close();
        }
    }

    private SsfEndpointResponse call(String method, String path, String query, String authorization, String body) {
        return this.endpoints.handle(new SsfEndpointRequest(method,
                URI.create(ISSUER + path + ((query != null) ? "?" + query : "")), authorization, body));
    }

    private SsfEndpointResponse call(String method, String path, String query, Map<String, Object> body) {
        return call(method, path, query, BEARER, (body != null) ? JSONObjectUtils.toJSONString(body) : null);
    }

    private static Map<String, Object> json(SsfEndpointResponse response) {
        try {
            return JSONObjectUtils.parse(response.body());
        }
        catch (ParseException ex) {
            throw new AssertionError("not a JSON object: " + response.body(), ex);
        }
    }

    private SsfStreamConfiguration createPollStream() {
        SsfEndpointResponse created = call("POST", "/streams", null,
                Map.of("events_requested",
                        List.of(SsfEventTypes.CAEP_SESSION_REVOKED, SsfEventTypes.RISC_ACCOUNT_DISABLED,
                                SsfEventTypes.SCIM_PROV_DEACTIVATE),
                        "delivery", Map.of("method", SsfDeliveryMethod.POLL.uri())));
        assertThat(created.status()).isEqualTo(201);
        return SsfStreamConfiguration.from(json(created));
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> poll(SsfStreamConfiguration stream, Map<String, Object> request) {
        SsfEndpointResponse response = call("POST", "/poll/" + stream.streamId(), null, request);
        assertThat(response.status()).isEqualTo(200);
        assertThat(json(response)).containsOnlyKeys("sets", "moreAvailable");
        return (Map<String, String>) json(response).get("sets");
    }

    /**
     * What tells by the path alone whether a request may be one for a transmitter, for a
     * thread that must not wait for the resolver: it says yes to every endpoint, of any
     * issuer, and no to what has not the shape of one.
     */
    @Test
    void pathThatHasTheShapeOfAnEndpointMayBeHandled() {
        String issuerPath = URI.create(ISSUER).getRawPath();
        for (String path : List.of(SsfTransmitterEndpointPaths.JWKS_PATH,
                SsfTransmitterEndpointPaths.CONFIGURATION_PATH, SsfTransmitterEndpointPaths.STATUS_PATH,
                SsfTransmitterEndpointPaths.ADD_SUBJECT_PATH, SsfTransmitterEndpointPaths.REMOVE_SUBJECT_PATH,
                SsfTransmitterEndpointPaths.VERIFICATION_PATH, SsfTransmitterEndpointPaths.POLL_PATH + "/stream-1")) {
            assertThat(SsfTransmitterEndpoints.mayHandle(issuerPath + path)).as(path).isTrue();
            assertThat(SsfTransmitterEndpoints.mayHandle("/unknown/issuer" + path)).as(path).isTrue();
            assertThat(this.endpoints.handles(URI.create(ISSUER + path))).as(path).isTrue();
        }
        assertThat(SsfTransmitterEndpoints.mayHandle(SsfTransmitterEndpoints.metadataPath(ISSUER))).isTrue();
        assertThat(SsfTransmitterEndpoints.mayHandle(SsfTransmitterEndpoints.WELL_KNOWN_PATH)).isTrue();
        assertThat(SsfTransmitterEndpoints.mayHandle("/.well-known/sse-configuration/tenants/one")).isTrue();

        assertThat(SsfTransmitterEndpoints.mayHandle(null)).isFalse();
        assertThat(SsfTransmitterEndpoints.mayHandle("")).isFalse();
        assertThat(SsfTransmitterEndpoints.mayHandle("/")).isFalse();
        assertThat(SsfTransmitterEndpoints.mayHandle(issuerPath + "/accounts")).isFalse();
        assertThat(SsfTransmitterEndpoints.mayHandle(SsfTransmitterEndpoints.WELL_KNOWN_PATH + "-other")).isFalse();
        assertThat(SsfTransmitterEndpoints.mayHandle("/.well-known/openid-configuration")).isFalse();
        assertThat(SsfTransmitterEndpoints.mayHandle(issuerPath + SsfTransmitterEndpointPaths.POLL_PATH)).isFalse();
    }

    /**
     * RFC 9110, section 15.5.14: a request body that is larger than the endpoints take is
     * answered with 413, before anybody is asked who is calling.
     */
    @Test
    void requestBodyThatIsTooLargeIsRefused() {
        this.endpoints.setMaxRequestSize(64);
        assertThat(call("POST", "/streams", null, null, "x".repeat(65)).status()).isEqualTo(413);
        // counted in bytes: 22 characters of three bytes each
        assertThat(call("POST", "/streams", null, null, "\u20ac".repeat(22)).status()).isEqualTo(413);
        assertThat(call("POST", "/streams", null, null, "\u20ac".repeat(21)).status()).isNotEqualTo(413);
        assertThat(call("POST", "/streams", null, null, "x".repeat(64)).status()).isNotEqualTo(413);
        assertThat(call("GET", "/streams", null, BEARER, null).status()).isEqualTo(200);
        assertThatIllegalArgumentException().isThrownBy(() -> this.endpoints.setMaxRequestSize(0));

        // the limit of a configuration does not take the place of one that was set,
        // also where that is the default
        this.endpoints.setDefaultMaxRequestSize(1024);
        assertThat(this.endpoints.getMaxRequestSize()).isEqualTo(64);
        this.endpoints.setMaxRequestSize(SsfTransmitterEndpoints.DEFAULT_MAX_REQUEST_SIZE);
        this.endpoints.setDefaultMaxRequestSize(1024);
        assertThat(this.endpoints.getMaxRequestSize()).isEqualTo(SsfTransmitterEndpoints.DEFAULT_MAX_REQUEST_SIZE);
        SsfTransmitterEndpoints untouched = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        untouched.setDefaultMaxRequestSize(1024);
        assertThat(untouched.getMaxRequestSize()).isEqualTo(1024);
    }

    @Test
    void handlesNothingButTheEndpointsOfAKnownTransmitter() {
        assertThat(this.endpoints.handles(URI.create("https://transmitter.example/streams"))).isFalse();
        assertThat(this.endpoints.handles(URI.create("https://transmitter.example/tenants/two/streams"))).isFalse();
        assertThat(this.endpoints.handles(URI.create("https://other.example/tenants/one/streams"))).isFalse();
        assertThat(this.endpoints.handles(URI.create(ISSUER + "/accounts"))).isFalse();
        assertThat(this.endpoints.handles(URI.create(ISSUER))).isFalse();
        assertThat(this.endpoints.handles(URI.create("/tenants/one/streams"))).isFalse();

        assertThat(this.endpoints.handles(URI.create(ISSUER + "/streams?stream_id=1"))).isTrue();
        assertThat(this.endpoints.handles(URI.create(ISSUER + "/poll/some-stream"))).isTrue();
        assertThat(this.endpoints
            .handles(URI.create("https://transmitter.example/.well-known/ssf-configuration/tenants/one"))).isTrue();
    }

    @Test
    void eventOfTheApplicationIsPublishedLikeAnyOther() throws Exception {
        String custom = "https://events.acme.example/door-opened";
        use(SsfTransmitterSettings.builder(ISSUER).eventsSupported(custom).build());
        SsfEndpointResponse created = call("POST", "/streams", null,
                Map.of("delivery", Map.of("method", SsfDeliveryMethod.POLL.uri())));
        String streamId = (String) json(created).get("stream_id");

        assertThat(this.transmitter
            .publish(SsfGenericEvent.of(custom, Map.of("door", "front", "initiating_entity", "system")), USER))
            .hasSize(1);

        Map<String, Object> sets = JSONObjectUtils
            .getJSONObject(json(call("POST", "/poll/" + streamId, null, Map.of())), "sets");
        String claims = new String(
                Base64.getUrlDecoder().decode(((String) sets.values().iterator().next()).split("\\.")[1]),
                StandardCharsets.UTF_8);
        assertThat(claims).contains("\"" + custom + "\":{").contains("\"door\":\"front\"");
    }

    @Test
    void requestWithoutCredentialsIsChallenged() {
        SsfEndpointResponse response = call("GET", "/streams", null, null, null);
        assertThat(response.status()).isEqualTo(401);
        assertThat(response.headers()).containsEntry("WWW-Authenticate", "Bearer");
    }

    @Test
    void requestWithAnotherTokenIsRefusedAsInvalidToken() {
        for (String authorization : List.of("Bearer other", "Basic dG9rZW46", "Bearer")) {
            SsfEndpointResponse response = call("POST", "/streams", null, authorization, "{}");
            assertThat(response.status()).as(authorization).isEqualTo(401);
            assertThat(response.headers()).containsEntry("WWW-Authenticate", "Bearer error=\"invalid_token\"");
        }
    }

    @Test
    void tokenInTheQueryIsNotAccepted() {
        assertThat(call("GET", "/streams", "access_token=token", null, null).status()).isEqualTo(401);
    }

    @Test
    void pollEndpointNeedsTheToken() {
        SsfStreamConfiguration stream = createPollStream();
        assertThat(call("POST", "/poll/" + stream.streamId(), null, null, "{}").status()).isEqualTo(401);
        assertThat(call("POST", "/poll/" + stream.streamId(), null, "Bearer other", "{}").status()).isEqualTo(401);
    }

    @Test
    void credentialsAreCheckedBeforeTheBody() {
        assertThat(call("PATCH", "/streams", null, "Bearer other", ";{ broken").status()).isEqualTo(401);
    }

    @Test
    void bodyThatIsNotJsonIsRefused() {
        for (String method : List.of("POST", "PATCH", "PUT")) {
            assertThat(call(method, "/streams", null, BEARER, ";{ broken").status()).as(method).isEqualTo(400);
        }
        assertThat(call("POST", "/verify", null, BEARER, "{\"stream_id\": ").status()).isEqualTo(400);
        assertThat(call("POST", "/streams", null, BEARER, null).status()).isEqualTo(400);
    }

    @Test
    void unknownStreamIsNotFound() {
        Map<String, Object> unknown = Map.of("stream_id", "unknown");
        assertThat(call("GET", "/streams", "stream_id=unknown", null).status()).isEqualTo(404);
        assertThat(call("DELETE", "/streams", "stream_id=unknown", null).status()).isEqualTo(404);
        assertThat(call("PATCH", "/streams", null, unknown).status()).isEqualTo(404);
        assertThat(call("PUT", "/streams", null, unknown).status()).isEqualTo(404);
        assertThat(call("GET", "/status", "stream_id=unknown", null).status()).isEqualTo(404);
        assertThat(call("POST", "/verify", null, unknown).status()).isEqualTo(404);
        assertThat(call("POST", "/poll/unknown", null, Map.of()).status()).isEqualTo(404);
    }

    @Test
    void streamOfAnotherReceiverIsNotFound() {
        SsfStreamConfiguration other = this.transmitter.streamManagementService()
            .createStream("other", SsfStreamRequest.poll(List.of(), null));
        assertThat(call("GET", "/streams", "stream_id=" + other.streamId(), null).status()).isEqualTo(404);
        assertThat(call("DELETE", "/streams", "stream_id=" + other.streamId(), null).status()).isEqualTo(404);
        assertThat(call("GET", "/streams", null, null).body()).isEqualTo("[]");
    }

    @Test
    void secondStreamOfAReceiverIsRefused() {
        createPollStream();
        assertThat(call("POST", "/streams", null, Map.of()).status()).isEqualTo(409);
    }

    @Test
    void pushEndpointHasToBeHttps() {
        // not without TLS to its own machine either: this is no transmitter of a
        // developer
        for (Object endpoint : List.of("http://receiver.example/push", "http://localhost:8080/push",
                "http://127.0.0.1/push", "receiver.example", "", 1)) {
            SsfEndpointResponse response = call("POST", "/streams", null,
                    Map.of("delivery", Map.of("method", SsfDeliveryMethod.PUSH.uri(), "endpoint_url", endpoint)));
            assertThat(response.status()).as(String.valueOf(endpoint)).isEqualTo(400);
        }
        assertThat(call("GET", "/streams", null, null).body()).isEqualTo("[]");
    }

    @Test
    void deliveryMethodHasToBeSupported() {
        assertThat(call("POST", "/streams", null, Map.of("delivery", Map.of("method", "urn:example:carrier-pigeon")))
            .status()).isEqualTo(400);
        use(SsfTransmitterSettings.builder(ISSUER).deliveryMethods(SsfDeliveryMethod.PUSH).build());
        assertThat(call("POST", "/streams", null, Map.of()).status()).isEqualTo(400);
    }

    @Test
    void membersOfTheWrongTypeAreRefused() {
        assertThat(call("POST", "/streams", null, Map.of("events_requested", "CaepSessionRevoked")).status())
            .isEqualTo(400);
        assertThat(call("POST", "/streams", null, Map.of("description", 1)).status()).isEqualTo(400);
        assertThat(call("POST", "/streams", null, Map.of("delivery", "poll")).status()).isEqualTo(400);
    }

    private SsfEndpointResponse preflight(String url) {
        return this.endpoints.handle(new SsfEndpointRequest("OPTIONS", URI.create(url),
                Map.of("Origin", "https://console.example", "Access-Control-Request-Method", "GET",
                        "Access-Control-Request-Headers", "x-requested-with"),
                null, null));
    }

    @Test
    void endpointsThatNeedCredentialsPermitNoOtherOrigin() {
        SsfStreamConfiguration stream = createPollStream();
        for (String path : List.of("/streams", "/status", "/verify", "/subjects/add", "/subjects/remove",
                "/poll/" + stream.streamId())) {
            SsfEndpointResponse preflight = preflight(ISSUER + path);
            assertThat(preflight.status()).as(path).isIn(401, 405);
            assertThat(preflight.headers().keySet()).as(path).noneMatch((name) -> name.startsWith("Access-Control-"));
        }
        SsfEndpointResponse read = call("GET", "/streams", null, null);
        assertThat(read.status()).isEqualTo(200);
        assertThat(read.headers()).doesNotContainKey("Access-Control-Allow-Origin");
        assertThat(this.endpoints.permitsCrossOrigin(URI.create(ISSUER + "/streams"))).isFalse();
        assertThat(this.endpoints.permitsCrossOrigin(URI.create("https://other.example/jwks"))).isFalse();
    }

    @Test
    void metadataAndKeysAreNotReadFromAnotherOriginWhenThatIsTurnedOff() {
        this.endpoints.setCorsEnabled(false);
        String metadata = "https://transmitter.example/.well-known/ssf-configuration/tenants/one";
        for (String url : List.of(metadata, ISSUER + "/jwks")) {
            assertThat(this.endpoints.permitsCrossOrigin(URI.create(url))).isFalse();
            SsfEndpointResponse preflight = preflight(url);
            assertThat(preflight.status()).isEqualTo(405);
            assertThat(preflight.headers()).doesNotContainKey("Access-Control-Allow-Origin");
            SsfEndpointResponse read = this.endpoints
                .handle(new SsfEndpointRequest("GET", URI.create(url), null, null));
            assertThat(read.status()).isEqualTo(200);
            assertThat(read.headers()).doesNotContainKey("Access-Control-Allow-Origin");
        }
        // what an integration has in its configuration does not undo it
        this.endpoints.setDefaultCorsEnabled(true);
        assertThat(this.endpoints.permitsCrossOrigin(URI.create(metadata))).isFalse();
    }

    @Test
    void metadataAndKeysAreReadFromAnyOrigin() {
        String metadata = "https://transmitter.example/.well-known/ssf-configuration/tenants/one";
        for (String url : List.of(metadata, ISSUER + "/jwks")) {
            assertThat(this.endpoints.permitsCrossOrigin(URI.create(url))).isTrue();
            SsfEndpointResponse read = this.endpoints
                .handle(new SsfEndpointRequest("GET", URI.create(url), null, null));
            assertThat(read.status()).isEqualTo(200);
            assertThat(read.headers()).containsEntry("Access-Control-Allow-Origin", "*")
                .doesNotContainKey("Access-Control-Allow-Credentials");
            SsfEndpointResponse preflight = preflight(url);
            assertThat(preflight.status()).isEqualTo(204);
            assertThat(preflight.body()).isNull();
            assertThat(preflight.headers()).containsEntry("Access-Control-Allow-Origin", "*")
                .containsEntry("Access-Control-Allow-Methods", "GET")
                .containsEntry("Access-Control-Allow-Headers", "x-requested-with")
                .doesNotContainKey("Access-Control-Allow-Credentials");
            // OPTIONS that is no preflight request is a method the document does not have
            assertThat(this.endpoints.handle(new SsfEndpointRequest("OPTIONS", URI.create(url), null, null)).status())
                .isEqualTo(405);
        }
    }

    @Test
    void metadataAndKeysNeedNoCredentials() {
        SsfEndpointResponse response = this.endpoints.handle(new SsfEndpointRequest("GET",
                URI.create("https://transmitter.example/.well-known/ssf-configuration/tenants/one"), null, null));
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.headers()).containsEntry("Content-Type", "application/json");
        Map<String, Object> claims = json(response);
        SsfTransmitterMetadata metadata = new SsfTransmitterMetadata((String) claims.get("issuer"), null, claims);
        assertThat(metadata.issuer()).isEqualTo(ISSUER);
        assertThat(metadata.version()).isEqualTo(SsfVersion.SSF_1_0);
        assertThat(metadata.deliveryMethodsSupported()).containsExactly(SsfDeliveryMethod.PUSH.uri(),
                SsfDeliveryMethod.POLL.uri());
        assertThat(metadata.configurationEndpoint()).hasToString(ISSUER + "/streams");
        assertThat(metadata.statusEndpoint()).hasToString(ISSUER + "/status");
        assertThat(metadata.verificationEndpoint()).hasToString(ISSUER + "/verify");
        assertThat(metadata.defaultSubjects()).isEqualTo("ALL");
        assertThat(metadata.authorizationSchemes()).containsExactly(Map.of("spec_urn", "urn:ietf:rfc:6750"));

        SsfEndpointResponse keys = call("GET", "/jwks", null, null, null);
        assertThat(keys.status()).isEqualTo(200);
        assertThat(json(keys)).containsKey("keys");
    }

    @Test
    void streamIsPolledWhenItNamesNoDelivery() {
        SsfEndpointResponse created = call("POST", "/streams", null, Map.of("description", "test"));
        assertThat(created.status()).isEqualTo(201);
        SsfStreamConfiguration stream = SsfStreamConfiguration.from(json(created));
        assertThat(stream.streamId()).isNotBlank();
        assertThat(stream.issuer()).isEqualTo(ISSUER);
        assertThat(stream.audience()).containsExactly("receiver");
        assertThat(stream.deliveryMethod()).isEqualTo(SsfDeliveryMethod.POLL.uri());
        assertThat(stream.deliveryEndpointUrl()).hasToString(ISSUER + "/poll/" + stream.streamId());
        assertThat(stream.description()).isEqualTo("test");
        // nothing in particular was asked for
        assertThat(stream.claims()).doesNotContainKey("events_requested");
        assertThat(stream.eventsDelivered()).isEqualTo(stream.eventsSupported()).isNotEmpty();
    }

    @Test
    void eventTypesTheTransmitterDoesNotKnowAreLeftOut() {
        use(SsfTransmitterSettings.builder(ISSUER)
            .eventsSupported("CaepSessionRevoked", "CaepCredentialChange")
            .build());
        SsfStreamConfiguration stream = SsfStreamConfiguration.from(json(call("POST", "/streams", null, Map
            .of("events_requested", List.of(SsfEventTypes.CAEP_SESSION_REVOKED, "https://example.com/unknown")))));
        assertThat(stream.eventsSupported()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED,
                SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        assertThat(stream.eventsRequested()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED,
                "https://example.com/unknown");
        assertThat(stream.eventsDelivered()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED);
    }

    @Test
    void pushStreamKeepsItsAuthorizationHeaderToItself() {
        SsfEndpointResponse created = call("POST", "/streams", null,
                SsfStreamRequest.push(URI.create("https://receiver.example/push"), "Bearer secret", List.of(), null)
                    .claims());
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body()).doesNotContain("secret");
        SsfStreamConfiguration stream = SsfStreamConfiguration.from(json(created));
        assertThat(stream.deliveryMethod()).isEqualTo(SsfDeliveryMethod.PUSH.uri());
        assertThat(stream.deliveryEndpointUrl()).hasToString("https://receiver.example/push");
        assertThat(call("POST", "/poll/" + stream.streamId(), null, Map.of()).status()).isEqualTo(404);
    }

    @Test
    void streamsAreListedReadAndDeleted() throws Exception {
        assertThat(call("GET", "/streams", null, null).body()).isEqualTo("[]");
        SsfStreamConfiguration stream = createPollStream();

        assertThat(JSONArrayUtils.parse(call("GET", "/streams", null, null).body())).hasSize(1);
        SsfEndpointResponse read = call("GET", "/streams", "stream_id=" + stream.streamId(), null);
        assertThat(read.status()).isEqualTo(200);
        assertThat(json(read)).isEqualTo(stream.claims());

        SsfEndpointResponse deleted = call("DELETE", "/streams", "stream_id=" + stream.streamId(), null);
        assertThat(deleted.status()).isEqualTo(204);
        assertThat(deleted.body()).isNull();
        assertThat(call("DELETE", "/streams", "stream_id=" + stream.streamId(), null).status()).isEqualTo(404);
        assertThat(call("GET", "/streams", null, null).body()).isEqualTo("[]");
    }

    @Test
    void updateChangesOnlyWhatItNames() {
        SsfStreamConfiguration stream = createPollStream();
        SsfEndpointResponse updated = call("PATCH", "/streams", null,
                Map.of("stream_id", stream.streamId(), "description", "updated"));
        assertThat(updated.status()).isEqualTo(200);
        SsfStreamConfiguration changed = SsfStreamConfiguration.from(json(updated));
        assertThat(changed.description()).isEqualTo("updated");
        assertThat(changed.eventsRequested()).isEqualTo(stream.eventsRequested());
        assertThat(changed.eventsDelivered()).isEqualTo(stream.eventsDelivered());
        assertThat(changed.deliveryEndpointUrl()).isEqualTo(stream.deliveryEndpointUrl());
    }

    @Test
    void replaceRemovesWhatItLeavesOut() {
        SsfStreamConfiguration stream = createPollStream();
        call("PATCH", "/streams", null, Map.of("stream_id", stream.streamId(), "description", "updated"));
        SsfEndpointResponse replaced = call("PUT", "/streams", null,
                Map.of("stream_id", stream.streamId(), "events_requested", List.of(SsfEventTypes.CAEP_SESSION_REVOKED),
                        "delivery", Map.of("method", SsfDeliveryMethod.POLL.uri())));
        assertThat(replaced.status()).isEqualTo(200);
        SsfStreamConfiguration changed = SsfStreamConfiguration.from(json(replaced));
        assertThat(changed.claims()).doesNotContainKey("description");
        assertThat(changed.eventsRequested()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(changed.eventsDelivered()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(changed.streamId()).isEqualTo(stream.streamId());
    }

    @Test
    void updateWithAnotherIssuerIsRefused() {
        SsfStreamConfiguration stream = createPollStream();
        assertThat(
                call("PATCH", "/streams", null, Map.of("stream_id", stream.streamId(), "iss", "https://other.example"))
                    .status())
            .isEqualTo(400);
        // what the transmitter supplied may come back as it was
        assertThat(call("PUT", "/streams", null, stream.claims()).status()).isEqualTo(200);
    }

    @Test
    void statusIsReadAndSet() {
        SsfStreamConfiguration stream = createPollStream();
        assertThat(json(call("GET", "/status", "stream_id=" + stream.streamId(), null)))
            .isEqualTo(Map.of("stream_id", stream.streamId(), "status", SsfStreamStatus.ENABLED));
        for (String status : List.of(SsfStreamStatus.PAUSED, SsfStreamStatus.DISABLED, SsfStreamStatus.ENABLED)) {
            SsfEndpointResponse updated = call("POST", "/status", "stream_id=" + stream.streamId(),
                    Map.of("stream_id", stream.streamId(), "status", status, "reason", "test"));
            assertThat(updated.status()).isEqualTo(200);
            assertThat(json(updated))
                .isEqualTo(Map.of("stream_id", stream.streamId(), "status", status, "reason", "test"));
        }
        assertThat(call("POST", "/status", null, Map.of("stream_id", stream.streamId(), "status", "sleeping")).status())
            .isEqualTo(400);
    }

    @Test
    void verificationEventIsAboutTheStreamAndEchoesTheState() throws Exception {
        SsfStreamConfiguration stream = createPollStream();
        SsfEndpointResponse requested = call("POST", "/verify", null,
                Map.of("stream_id", stream.streamId(), "state", "abc"));
        assertThat(requested.status()).isEqualTo(204);
        assertThat(requested.body()).isNull();

        Map<String, String> sets = poll(stream, Map.of("maxEvents", 10, "returnImmediately", true));
        assertThat(sets).hasSize(1);
        Map<String, Object> claims = SignedJWT.parse(sets.values().iterator().next()).getJWTClaimsSet().getClaims();
        assertThat(sets).containsOnlyKeys((String) claims.get("jti"));
        assertThat(claims.get("iss")).isEqualTo(ISSUER);
        assertThat(claims.get("txn")).asString().isNotBlank();
        assertThat(claims.get("aud")).isEqualTo(List.of("receiver"));
        // SSF 1.0, section 8.1.4.1
        assertThat(claims.get("sub_id")).isEqualTo(Map.of("format", "opaque", "id", stream.streamId()));
        assertThat(claims.get("events"))
            .isEqualTo(Map.of(SsfEventTypes.SSF_STREAM_VERIFICATION, Map.of("state", "abc")));
    }

    @Test
    void pollRequestThatIsRefusedAcknowledgesNothing() {
        SsfStreamConfiguration stream = createPollStream();
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        Map<String, String> offered = poll(stream, Map.of());
        assertThat(offered).hasSize(2);
        List<String> jtis = List.copyOf(offered.keySet());
        // RFC 8936, section 2.4.4: the request is in error as a whole
        assertThat(
                call("POST", "/poll/" + stream.streamId(), null, Map.of("ack", List.of(jtis.get(0)), "maxEvents", -1))
                    .status())
            .isEqualTo(400);
        assertThat(
                call("POST", "/poll/" + stream.streamId(), null, Map.of("ack", List.of(jtis.get(0)), "setErrs", "none"))
                    .status())
            .isEqualTo(400);
        // numbers that are negative and look good as an int: -2^32 is 0 there, -0.5 as
        // well
        for (Object maxEvents : List.of(-4294967296L, -0.5, -1e300, 1.5)) {
            assertThat(call("POST", "/poll/" + stream.streamId(), null,
                    Map.of("ack", List.of(jtis.get(0)), "maxEvents", maxEvents))
                .status()).as("maxEvents " + maxEvents).isEqualTo(400);
        }
        assertThat(call("POST", "/poll/" + stream.streamId(), null,
                Map.of("setErrs", Map.of(jtis.get(1), Map.of("err", "invalid_request")), "maxEvents", "many"))
            .status()).isEqualTo(400);
        // so both are offered again
        assertThat(poll(stream, Map.of())).isEqualTo(offered);
    }

    @Test
    void setsStayUntilTheyAreAcknowledged() {
        SsfStreamConfiguration stream = createPollStream();
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.transmitter.publish(SsfRiscEvent.of("RiscAccountDisabled", Map.of("reason", "hijacking")), USER);
        this.transmitter.publish(SsfScimEvent.of(SsfEventTypes.SCIM_PROV_DEACTIVATE,
                SsfScimSubject.from(SsfSubject.from(SsfSubjectIdentifiers.scim("/Users/1"))), null));

        assertThat(poll(stream, Map.of("maxEvents", 0))).isEmpty();
        Map<String, String> first = poll(stream, Map.of("maxEvents", 2));
        assertThat(first).hasSize(2);
        assertThat(json(call("POST", "/poll/" + stream.streamId(), null, Map.of("maxEvents", 2))).get("moreAvailable"))
            .isEqualTo(true);
        // not acknowledged, so offered again
        assertThat(poll(stream, Map.of("maxEvents", 2))).isEqualTo(first);

        Map<String, String> second = poll(stream, Map.of("ack", List.copyOf(first.keySet())));
        assertThat(second).hasSize(1).doesNotContainKeys(first.keySet().toArray(String[]::new));
        // a SET the receiver reports an error for is not offered again either
        Map<String, Object> errors = Map.of(second.keySet().iterator().next(),
                Map.of("err", "invalid_request", "description", "test"));
        assertThat(poll(stream, Map.of("maxEvents", 0, "setErrs", errors, "ack", List.of("unknown")))).isEmpty();
        assertThat(poll(stream, Map.of("returnImmediately", false))).isEmpty();
    }

    @Test
    void eventTheStreamDoesNotDeliverIsNotQueued() {
        SsfStreamConfiguration stream = createPollStream();
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepCredentialChange", null), USER)).isEmpty();
        assertThat(poll(stream, Map.of())).isEmpty();
    }

    @Test
    void pausedStreamHoldsItsEvents() {
        SsfStreamConfiguration stream = createPollStream();
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        assertThat(call("POST", "/verify", null, Map.of("stream_id", stream.streamId())).status()).isEqualTo(204);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        assertThat(poll(stream, Map.of())).isEmpty();

        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(poll(stream, Map.of())).hasSize(2);
    }

    /**
     * The status of a stream changes between the look at the stream an event is published
     * with and its SET being queued: the SET is where the stream is now, not held for a
     * stream that was enabled meanwhile, which nothing would release again.
     */
    @Test
    void setQueuedWhileTheStatusOfItsStreamChangesFollowsTheStream() {
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                return super.enqueueIfAbsent(entry);
            }
        };
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();

        // paused when the event is published, enabled before its SET is queued
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        beforeQueued.set(() -> this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null));
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        Map<String, String> released = poll(stream, Map.of());
        assertThat(released).hasSize(1);
        poll(stream, Map.of("ack", List.copyOf(released.keySet())));

        // and the other way: enabled when it is published, paused before it is queued
        beforeQueued.set(() -> this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null));
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        assertThat(poll(stream, Map.of())).isEmpty();
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(poll(stream, Map.of())).hasSize(1);

        // deleted before it is queued: nothing waits for a stream that is gone
        beforeQueued.set(() -> this.transmitter.streamManagementService().deleteStream("receiver", stream.streamId()));
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.POLL, ISSUER, stream.streamId());
        assertThat(outbox.count(owner, SsfOutboxStatus.PENDING) + outbox.count(owner, SsfOutboxStatus.HELD)).isZero();
    }

    /**
     * A stream is disabled, and before the delivery has dropped what waited for it, it is
     * enabled again and gets an event: the change that was made first is told to the
     * delivery first, so that the event of the stream that is enabled is not dropped for
     * the stream that was disabled.
     */
    @Test
    void streamThatIsEnabledAgainKeepsWhatIsPublishedWhileItsDisablingIsStillUnderWay() throws Exception {
        AtomicReference<Runnable> beforeDropped = new AtomicReference<>();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public int discardQueued(SsfOutboxOwner owner, Collection<String> exceptTypes) {
                Runnable meanwhile = beforeDropped.getAndSet(null);
                if (meanwhile != null) {
                    meanwhile.run();
                }
                return super.discardQueued(owner, exceptTypes);
            }
        };
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();

        ExecutorService other = Executors.newSingleThreadExecutor();
        try {
            AtomicReference<Future<?>> enabledAndPublished = new AtomicReference<>();
            beforeDropped.set(() -> {
                enabledAndPublished.set(other.submit(() -> {
                    this.transmitter.streamManagementService()
                        .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
                    this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
                }));
                try {
                    // it gets its turn when the disabling is done; if it got it now, what
                    // it publishes would be dropped right after
                    enabledAndPublished.get().get(500, TimeUnit.MILLISECONDS);
                }
                catch (TimeoutException ex) {
                    // as it should be: it waits
                }
                catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            });
            this.transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
            enabledAndPublished.get().get(30, TimeUnit.SECONDS);
        }
        finally {
            other.shutdownNow();
        }
        assertThat(poll(stream, Map.of())).hasSize(1);
    }

    /**
     * A stream is disabled while a SET is queued for it, which the publisher sees when it
     * reads the stream again. Before it has told the delivery, the stream is enabled and
     * gets another event: the publisher tells the delivery while the streams are locked,
     * so that what it drops for the disabled stream is not the event of the enabled one.
     */
    @Test
    void publisherThatFindsItsStreamDisabledDoesNotDropWhatIsPublishedOnceItIsEnabledAgain() throws Exception {
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        AtomicReference<Runnable> beforeDropped = new AtomicReference<>();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                return super.enqueueIfAbsent(entry);
            }

            @Override
            public int discardQueued(SsfOutboxOwner owner, Collection<String> exceptTypes) {
                Runnable meanwhile = beforeDropped.getAndSet(null);
                if (meanwhile != null) {
                    meanwhile.run();
                }
                return super.discardQueued(owner, exceptTypes);
            }
        };
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();

        ExecutorService other = Executors.newSingleThreadExecutor();
        try {
            AtomicReference<Future<?>> enabledAndPublished = new AtomicReference<>();
            beforeQueued.set(() -> {
                this.transmitter.streamManagementService()
                    .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
                // from here on it is the publisher that drops
                beforeDropped.set(() -> {
                    enabledAndPublished.set(other.submit(() -> {
                        this.transmitter.streamManagementService()
                            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
                        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
                    }));
                    try {
                        // it gets its turn when the publisher is done; if it got it now,
                        // what it publishes would be dropped right after
                        enabledAndPublished.get().get(500, TimeUnit.MILLISECONDS);
                    }
                    catch (TimeoutException ex) {
                        // as it should be: it waits
                    }
                    catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                });
            });
            this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            enabledAndPublished.get().get(30, TimeUnit.SECONDS);
        }
        finally {
            other.shutdownNow();
        }
        assertThat(poll(stream, Map.of())).hasSize(1);
    }

    /**
     * A publisher finds its stream changed and cannot have the lock of the streams. The
     * SET the outbox has taken is published: the publisher does not fail and takes
     * nothing back, and its stream is put right behind it, once the lock is to be had.
     */
    @Test
    void publisherThatCannotLockTheStreamsLeavesItsStreamToBePutRight() throws Exception {
        AtomicBoolean locked = new AtomicBoolean();
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        InMemorySsfOutboxStore outbox = createPollStreamOutbox(beforeQueued);
        SsfStreamConfiguration stream = createPollStreamOfTransmitterWith(locked, outbox);
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.POLL, ISSUER, stream.streamId());

        // disabled before the SET is queued: it waits for a stream that keeps nothing
        beforeQueued.set(() -> changeAndLock(stream, SsfStreamStatus.DISABLED, locked));
        assertThat(publishInterrupted()).hasSize(1);
        assertThat(outbox.count(owner, SsfOutboxStatus.PENDING)).isEqualTo(1);
        locked.set(false);
        await(() -> outbox.count(owner, SsfOutboxStatus.PENDING) == 0);
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(poll(stream, Map.of())).isEmpty();

        // paused when the event is published, enabled before the SET is queued: it is
        // held for a stream that is enabled
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        beforeQueued.set(() -> changeAndLock(stream, SsfStreamStatus.ENABLED, locked));
        assertThat(publishInterrupted()).hasSize(1);
        assertThat(outbox.count(owner, SsfOutboxStatus.HELD)).isEqualTo(1);
        locked.set(false);
        await(() -> outbox.count(owner, SsfOutboxStatus.HELD) == 0);
        assertThat(poll(stream, Map.of())).hasSize(1);
    }

    /**
     * An event is published in a transaction, and the status of its stream changes before
     * the transaction commits. The change does not see the SET, and nobody else does
     * before the commit: the stream is looked at again when the transaction has
     * committed, not before, which would find nothing to put right.
     */
    @Test
    void setQueuedInATransactionFollowsItsStreamWhenTheTransactionHasCommitted() throws Exception {
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        List<SsfOutboxEntry> uncommitted = new ArrayList<>();
        List<Runnable> afterCommit = new ArrayList<>();
        AtomicBoolean inTransaction = new AtomicBoolean();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                if (inTransaction.get()) {
                    // there for others when the transaction has committed
                    uncommitted.add(entry);
                    return Optional.of(entry);
                }
                return super.enqueueIfAbsent(entry);
            }
        };
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .afterCommit((task) -> {
                if (inTransaction.get()) {
                    afterCommit.add(task);
                }
                else {
                    task.run();
                }
            })
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.POLL, ISSUER, stream.streamId());

        // paused when the event is published, enabled before the transaction commits
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        beforeQueued.set(() -> {
            inTransaction.set(false);
            this.transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
            inTransaction.set(true);
        });
        inTransaction.set(true);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        assertThat(outbox.count(owner, SsfOutboxStatus.HELD)).isZero();
        // the commit
        inTransaction.set(false);
        uncommitted.forEach(outbox::enqueueIfAbsent);
        assertThat(outbox.count(owner, SsfOutboxStatus.HELD)).isEqualTo(1);
        afterCommit.forEach(Runnable::run);

        await(() -> outbox.count(owner, SsfOutboxStatus.HELD) == 0);
        assertThat(poll(stream, Map.of())).hasSize(1);
    }

    /**
     * The stream cannot be read when it is looked at again, after its SET is queued. The
     * SET is published: the publisher does not fail, as publishing again under the same
     * key would find the SET and look no further, and the stream is put right behind it.
     */
    @Test
    void publisherThatCannotReadItsStreamAgainLeavesItToBePutRight() throws Exception {
        AtomicBoolean away = new AtomicBoolean();
        InMemorySsfStreamStore streams = new InMemorySsfStreamStore() {
            @Override
            public Optional<SsfEventStream> find(String issuer, String streamId) {
                if (away.getAndSet(false)) {
                    throw new IllegalStateException("The database is away");
                }
                return super.find(issuer, streamId);
            }
        };
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        InMemorySsfOutboxStore outbox = createPollStreamOutbox(beforeQueued);
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .streamStore(streams)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.POLL, ISSUER, stream.streamId());

        // paused when the event is published, enabled before its SET is queued
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        beforeQueued.set(() -> {
            this.transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
            away.set(true);
        });
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER, "revoked-1")).hasSize(1);
        assertThat(away).isFalse();

        await(() -> outbox.count(owner, SsfOutboxStatus.HELD) == 0);
        assertThat(poll(stream, Map.of())).hasSize(1);
    }

    /**
     * A SET is queued for a stream that was disabled a moment before, by a publisher that
     * has not looked at the stream again yet when the stream is enabled. A disabled
     * stream keeps nothing for later (SSF 1.0, section 8.1.2): the stream that is enabled
     * does not deliver it.
     */
    @Test
    void streamThatIsEnabledAgainDoesNotDeliverWhatWasQueuedWhileItWasDisabled() {
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        InMemorySsfOutboxStore outbox = createPollStreamOutbox(beforeQueued);
        List<Runnable> afterCommit = new ArrayList<>();
        AtomicBoolean inTransaction = new AtomicBoolean();
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .afterCommit((task) -> {
                if (inTransaction.get()) {
                    afterCommit.add(task);
                }
                else {
                    task.run();
                }
            })
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.POLL, ISSUER, stream.streamId());

        beforeQueued.set(() -> {
            inTransaction.set(false);
            this.transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
            inTransaction.set(true);
        });
        inTransaction.set(true);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        inTransaction.set(false);
        assertThat(outbox.count(owner, SsfOutboxStatus.PENDING)).isEqualTo(1);

        // enabled before the publisher has looked at its stream again
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(poll(stream, Map.of())).isEmpty();
        afterCommit.forEach(Runnable::run);
        assertThat(poll(stream, Map.of())).isEmpty();
    }

    /**
     * A publisher reads its stream, and before its SET is queued the stream is disabled
     * and enabled again. Nothing tells the SET from one that was published now, but for
     * the generation of the stream it was queued for: it is of before the stream was
     * disabled and is not handed out, and what is published now is.
     */
    @Test
    void setOfAPublisherThatReadItsStreamBeforeItWasDisabledIsNotDeliveredLater() {
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        InMemorySsfOutboxStore outbox = createPollStreamOutbox(beforeQueued);
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.POLL, ISSUER, stream.streamId());

        beforeQueued.set(() -> {
            this.transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
            this.transmitter.streamManagementService()
                .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        });
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        assertThat(outbox.count(owner, SsfOutboxStatus.PENDING)).isEqualTo(1);
        List<String> now = this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);

        assertThat(poll(stream, Map.of())).containsOnlyKeys(now);
        // and it is gone, not kept behind what is handed out
        assertThat(outbox.count(owner, SsfOutboxStatus.PENDING)).isEqualTo(1);
        // a verification event is sent whatever the status is, and whatever it was
        assertThat(call("POST", "/verify", null, Map.of("stream_id", stream.streamId())).status()).isEqualTo(204);
        assertThat(poll(stream, Map.of())).hasSize(2);
    }

    /**
     * A stream is disabled and enabled again while a poll is under way, after the poll
     * read the stream: what the poll hands out is told by the stream as it is when the
     * SETs are read, so a SET of the generation before is not handed out with one of this
     * generation.
     */
    @Test
    void pollThatSpansADisablingHandsOutNothingOfTheGenerationBefore() {
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        AtomicReference<Runnable> beforeRead = new AtomicReference<>();
        AtomicInteger registrationsRead = new AtomicInteger();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                return super.enqueueIfAbsent(entry);
            }

            @Override
            public List<SsfOutboxEntry> findPending(SsfOutboxOwner owner, int limit) {
                Runnable meanwhile = beforeRead.getAndSet(null);
                if (meanwhile != null) {
                    meanwhile.run();
                }
                return super.findPending(owner, limit);
            }
        };
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .receiverRegistrationStore(new InMemorySsfReceiverRegistrationStore() {
                @Override
                public Optional<SsfReceiverRegistration> findByName(String issuer, String name) {
                    registrationsRead.incrementAndGet();
                    return super.findByName(issuer, name);
                }
            })
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();

        // a poll of a stream that is enabled asks about its receiver once, for how long
        // it may stay away, and not again to tell which events go out whatever the
        // status and the generation are
        registrationsRead.set(0);
        assertThat(this.transmitter.pollService().poll("receiver", stream.streamId(), Map.of()).get("sets"))
            .isEqualTo(Map.of());
        assertThat(registrationsRead).hasValue(1);

        AtomicReference<List<String>> now = new AtomicReference<>();
        beforeRead.set(() -> {
            // published by one that read the stream before it was disabled
            beforeQueued.set(() -> {
                this.transmitter.streamManagementService()
                    .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
                this.transmitter.streamManagementService()
                    .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
            });
            this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            // and by one that read it as it is now
            now.set(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER));
        });
        @SuppressWarnings("unchecked")
        Map<String, String> sets = (Map<String, String>) this.transmitter.pollService()
            .poll("receiver", stream.streamId(), Map.of())
            .get("sets");
        assertThat(sets).containsOnlyKeys(now.get());
    }

    /**
     * A node that stopped between queueing a SET and looking at its stream again may have
     * left a SET that waits as the stream was. A transmitter that starts puts its streams
     * right.
     */
    @Test
    void transmitterThatStartsPutsRightWhatWaitsForItsStreams() throws Exception {
        InMemorySsfStreamStore streams = new InMemorySsfStreamStore();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore();
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .streamStore(streams)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.POLL, ISSUER, stream.streamId());
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        assertThat(outbox.count(owner, SsfOutboxStatus.HELD)).isEqualTo(1);
        // the stream is enabled and nobody told the delivery
        SsfEventStream paused = streams.find(ISSUER, stream.streamId()).orElseThrow();
        streams.save(paused.toBuilder().status(SsfStreamStatus.ENABLED, null).build());
        close();

        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .streamStore(streams)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        await(() -> outbox.count(owner, SsfOutboxStatus.HELD) == 0);
        assertThat(poll(stream, Map.of())).hasSize(1);
    }

    /**
     * The same, with a store that is away at the moment the transmitter starts: the
     * streams are asked for again.
     */
    @Test
    void transmitterThatCannotReadItsStreamsWhenItStartsAsksAgain() throws Exception {
        AtomicBoolean away = new AtomicBoolean();
        InMemorySsfStreamStore streams = new InMemorySsfStreamStore() {
            @Override
            public List<SsfEventStream> findAll(String issuer) {
                if (away.getAndSet(false)) {
                    throw new IllegalStateException("The database is away");
                }
                return super.findAll(issuer);
            }
        };
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore();
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .streamStore(streams)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.POLL, ISSUER, stream.streamId());
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        SsfEventStream paused = streams.find(ISSUER, stream.streamId()).orElseThrow();
        streams.save(paused.toBuilder().status(SsfStreamStatus.ENABLED, null).build());
        close();

        away.set(true);
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .streamStore(streams)
            .outboxStore(outbox)
            .build();
        assertThat(away).isFalse();
        assertThat(outbox.count(owner, SsfOutboxStatus.HELD)).isEqualTo(1);
        await(() -> outbox.count(owner, SsfOutboxStatus.HELD) == 0);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("waited ten seconds").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    /**
     * Publishes on a thread that is interrupted while its SET is queued, so that it does
     * not wait for the lock.
     */
    private List<String> publishInterrupted() {
        try {
            return this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        }
        finally {
            Thread.interrupted();
        }
    }

    private void changeAndLock(SsfStreamConfiguration stream, String status, AtomicBoolean locked) {
        this.transmitter.streamManagementService().updateStatus("receiver", stream.streamId(), status, null);
        locked.set(true);
        // so that the publisher gives up at once and not when its patience ends
        Thread.currentThread().interrupt();
    }

    private static InMemorySsfOutboxStore createPollStreamOutbox(AtomicReference<Runnable> beforeQueued) {
        return new InMemorySsfOutboxStore() {
            @Override
            public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                return super.enqueueIfAbsent(entry);
            }
        };
    }

    /**
     * A transmitter whose lock of the streams is not to be had while {@code locked}.
     */
    private SsfStreamConfiguration createPollStreamOfTransmitterWith(AtomicBoolean locked,
            InMemorySsfOutboxStore outbox) {
        SsfTransmitterLock lock = new SsfTransmitterLock() {
            @Override
            public boolean tryAcquire(String name, String holder, Duration lease) {
                return !locked.get() && SsfTransmitterLock.local().tryAcquire(name, holder, lease);
            }

            @Override
            public void release(String name, String holder) {
                SsfTransmitterLock.local().release(name, holder);
            }
        };
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .lock(lock)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        return createPollStream();
    }

    @Test
    void disabledStreamDropsItsEvents() {
        SsfStreamConfiguration stream = createPollStream();
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
        assertThat(call("POST", "/verify", null, Map.of("stream_id", stream.streamId())).status()).isEqualTo(204);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).isEmpty();
        assertThat(poll(stream, Map.of())).isEmpty();

        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(poll(stream, Map.of())).isEmpty();
    }

    @Test
    void streamGetsOnlyItsSubjectsWhenThatIsTheDefault() {
        use(SsfTransmitterSettings.builder(ISSUER)
            .defaultSubjects(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE)
            .build());
        SsfStreamConfiguration stream = createPollStream();
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).isEmpty();

        Map<String, Object> subject = Map.of("stream_id", stream.streamId(), "subject", USER.raw(), "verified", true);
        assertThat(call("POST", "/subjects/add", null, subject).status()).isEqualTo(200);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        // a complex subject with that user
        SsfSubject session = SsfSubject
            .from(SsfSubjectIdentifiers.complex(USER.raw(), SsfSubjectIdentifiers.opaque("session-1")));
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), session)).hasSize(1);
        SsfSubject other = SsfSubject.from(SsfSubjectIdentifiers.email("other@example.com"));
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), other)).isEmpty();

        assertThat(call("POST", "/subjects/add", null, subject).status()).isEqualTo(200);
        assertThat(call("POST", "/subjects/remove", null, subject).status()).isEqualTo(204);
        // the paths of the examples of the specification, with a colon, are not the ones
        // of this transmitter: a receiver has them from the metadata
        assertThat(SsfTransmitterEndpoints.mayHandle("/subjects:add")).isFalse();
        assertThat(SsfTransmitterEndpoints.mayHandle("/subjects%3Aadd")).isFalse();
        assertThat(call("POST", "/subjects:add", null, subject).status()).isEqualTo(404);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).isEmpty();
        assertThat(call("POST", "/subjects/add", null, Map.of("stream_id", stream.streamId(), "subject", Map.of()))
            .status()).isEqualTo(400);
    }

    /**
     * A receiver follows a trust domain, a {@code uri} subject without a path: where the
     * transmitter is told so, its stream gets the events of the workloads of that domain,
     * and of no other.
     */
    @Test
    void streamThatFollowsAnOriginGetsTheEventsOfWhatIsUnderItWhereThatIsAskedFor() {
        SsfSubject workload = SsfSubject
            .from(SsfSubjectIdentifiers.uri("wimse://trust.example.com/workload/payment-service"));
        SsfSubject elsewhere = SsfSubject.from(SsfSubjectIdentifiers.uri("wimse://other.example.com/workload/payment"));
        SsfSubject lookalike = SsfSubject
            .from(SsfSubjectIdentifiers.uri("wimse://trust.example.com.evil.example/workload/payment"));
        Map<String, Object> domain = SsfSubjectIdentifiers.uri("wimse://trust.example.com");

        // not unless the transmitter is told: SSF 1.0 matches a subject with itself
        use(SsfTransmitterSettings.builder(ISSUER)
            .defaultSubjects(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE)
            .build());
        SsfStreamConfiguration exact = createPollStream();
        assertThat(
                call("POST", "/subjects/add", null, Map.of("stream_id", exact.streamId(), "subject", domain)).status())
            .isEqualTo(200);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), workload)).isEmpty();

        use(SsfTransmitterSettings.builder(ISSUER)
            .defaultSubjects(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE)
            .build(), SsfSubjectMatcher.uriOrigin());
        SsfStreamConfiguration stream = createPollStream();
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), workload)).isEmpty();
        assertThat(
                call("POST", "/subjects/add", null, Map.of("stream_id", stream.streamId(), "subject", domain)).status())
            .isEqualTo(200);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), workload)).hasSize(1);
        // the domain itself, as an event about its trust anchors names it
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), SsfSubject.from(domain)))
            .hasSize(1);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), elsewhere)).isEmpty();
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), lookalike)).isEmpty();
        // a subject of another format that happens to hold such a URI is not one
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null),
                SsfSubject.from(SsfSubjectIdentifiers.opaque("wimse://trust.example.com/workload/payment-service"))))
            .isEmpty();
    }

    /**
     * And the other way: a receiver that gets all subjects and removed a trust domain
     * gets nothing of its workloads.
     */
    @Test
    void streamThatRemovedAnOriginGetsNoEventsOfWhatIsUnderItWhereThatIsAskedFor() {
        use(SsfTransmitterSettings.builder(ISSUER).build(), SsfSubjectMatcher.uriOrigin());
        SsfStreamConfiguration stream = createPollStream();
        SsfSubject workload = SsfSubject
            .from(SsfSubjectIdentifiers.uri("spiffe://trust.example.com/ns/production/sa/payment-service"));
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), workload)).hasSize(1);

        assertThat(call("POST", "/subjects/remove", null, Map.of("stream_id", stream.streamId(), "subject",
                SsfSubjectIdentifiers.uri("spiffe://trust.example.com/")))
            .status()).isEqualTo(204);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), workload)).isEmpty();
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
    }

    /**
     * What stands for a subject is the application's to say: here every path above a
     * {@code uri} subject does, next to its origin.
     */
    @Test
    void applicationSaysWhichSubjectsStandForAnother() {
        SsfSubjectMatcher parents = (subject) -> {
            List<Map<String, Object>> standingFor = new ArrayList<>();
            if (subject.raw().get("uri") instanceof String uri) {
                for (int slash = uri.lastIndexOf('/'); slash > uri.indexOf("://") + 2; slash = uri.lastIndexOf('/',
                        slash - 1)) {
                    standingFor.add(SsfSubjectIdentifiers.uri(uri.substring(0, slash)));
                }
            }
            return standingFor;
        };
        use(SsfTransmitterSettings.builder(ISSUER)
            .defaultSubjects(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE)
            .build(), SsfSubjectMatcher.anyOf(List.of(SsfSubjectMatcher.uriOrigin(), parents)));
        SsfStreamConfiguration stream = createPollStream();
        assertThat(call("POST", "/subjects/add", null,
                Map.of("stream_id", stream.streamId(), "subject",
                        SsfSubjectIdentifiers.uri("spiffe://trust.example.com/ns/production")))
            .status()).isEqualTo(200);

        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null),
                SsfSubject.from(SsfSubjectIdentifiers.uri("spiffe://trust.example.com/ns/production/sa/payment"))))
            .hasSize(1);
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null),
                SsfSubject.from(SsfSubjectIdentifiers.uri("spiffe://trust.example.com/ns/staging/sa/payment"))))
            .isEmpty();
    }

    @Test
    void scimEventWithoutAScimSubjectIsRefusedWithAReason() {
        // what a relay reads from a SET whose sub_id is not a scim identifier
        SsfScimEvent event = new SsfScimEvent(SsfEventTypes.SCIM_PROV_DEACTIVATE,
                SsfScimOperation.of(SsfEventTypes.SCIM_PROV_DEACTIVATE), null, Map.of());
        assertThatIllegalArgumentException().isThrownBy(() -> this.transmitter.publish(event))
            .withMessageContaining("publish(event, subject)");
        assertThatIllegalArgumentException().isThrownBy(() -> this.transmitter.publish(event, "key-1"))
            .withMessageContaining("publish(event, subject)");
        // and with the subject it is published
        createPollStream();
        assertThat(this.transmitter.publish(event, USER)).hasSize(1);
    }

    @Test
    void aDiscardedSetDoesNotConsumeTheOnlySlotInAPoll() {
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        InMemorySsfOutboxStore outbox = createPollStreamOutbox(beforeQueued);
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();
        beforeQueued.set(() -> {
            var management = this.transmitter.streamManagementService();
            management.updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
            management.updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        });
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        List<String> fresh = this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        assertThat(fresh).hasSize(1);
        assertThat(poll(stream, Map.of("maxEvents", 1))).containsOnlyKeys(fresh);
    }

    @Test
    void setOfAStreamThatWasDisabledWhileThePollReadAgainIsNotHandedOut() {
        AtomicReference<Runnable> beforeQueued = new AtomicReference<>();
        AtomicReference<Runnable> afterDropped = new AtomicReference<>();
        InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore() {
            @Override
            public Optional<SsfOutboxEntry> enqueueIfAbsent(SsfOutboxEntry entry) {
                Runnable change = beforeQueued.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                return super.enqueueIfAbsent(entry);
            }

            @Override
            public int delete(String kind, Collection<String> ids) {
                int deleted = super.delete(kind, ids);
                Runnable change = afterDropped.getAndSet(null);
                if (change != null) {
                    change.run();
                }
                return deleted;
            }
        };
        close();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .outboxStore(outbox)
            .build();
        this.endpoints = new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
        SsfStreamConfiguration stream = createPollStream();
        Runnable disabledAndEnabled = () -> {
            var management = this.transmitter.streamManagementService();
            management.updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, null);
            management.updateStatus("receiver", stream.streamId(), SsfStreamStatus.ENABLED, null);
        };
        // one SET of the stream as it was before, which the poll drops, and one of it as
        // it is when the poll begins
        beforeQueued.set(disabledAndEnabled);
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        List<String> ofTheStreamAsItWas = this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        List<String> fresh = new ArrayList<>();
        // between the two reads of the poll the stream is disabled and enabled again
        afterDropped.set(() -> {
            disabledAndEnabled.run();
            fresh.addAll(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER));
            fresh.addAll(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER));
        });
        Map<String, String> polled = poll(stream, Map.of("maxEvents", 2));
        assertThat(polled).doesNotContainKeys(ofTheStreamAsItWas.toArray(String[]::new));
        // and what is of the stream as it is now is all there: the poll read once more
        // for the place the dropped SET took
        assertThat(fresh).hasSize(2);
        assertThat(polled.keySet()).containsExactlyInAnyOrderElementsOf(fresh);
    }

    @Test
    void transmitterWhoseReceiversDoNotManageSubjectsHasNoEndpointsForThem() {
        use(SsfTransmitterSettings.builder(ISSUER).subjectManagementEnabled(false).build());
        // SSF 1.0, section 7.1: both endpoints are optional
        Map<String, Object> metadata = this.transmitter.metadata().claims();
        assertThat(metadata).doesNotContainKeys("add_subject_endpoint", "remove_subject_endpoint")
            .containsKeys("configuration_endpoint", "status_endpoint", "verification_endpoint")
            .containsEntry("default_subjects", "ALL");
        SsfStreamConfiguration stream = createPollStream();
        Map<String, Object> subject = Map.of("stream_id", stream.streamId(), "subject", USER.raw());
        assertThat(call("POST", "/subjects/add", null, subject).status()).isEqualTo(404);
        assertThat(call("POST", "/subjects/remove", null, subject).status()).isEqualTo(404);
        // also for who has no credentials: the endpoints are not there
        assertThat(call("POST", "/subjects/add", null, null, null).status()).isEqualTo(404);
        // and whatever is sent: a body that is too large is not looked at either
        this.endpoints.setMaxRequestSize(64);
        assertThat(call("POST", "/subjects/add", null, null, "x".repeat(65)).status()).isEqualTo(404);
        assertThat(call("POST", "/streams", null, null, "x".repeat(65)).status()).isEqualTo(413);
        // and the stream gets the events of every subject
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
    }

    @Test
    void subjectsOfAStreamAreTheOnesOfTheApplicationWhereReceiversDoNotManageThem() {
        use(SsfTransmitterSettings.builder(ISSUER)
            .subjectManagementEnabled(false)
            .defaultSubjects(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE)
            .build());
        SsfStreamConfiguration stream = createPollStream();
        assertThat(call("POST", "/subjects/add", null, Map.of("stream_id", stream.streamId(), "subject", USER.raw()))
            .status()).isEqualTo(404);
        // nothing until the application says whose events the stream gets
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).isEmpty();
    }

}
