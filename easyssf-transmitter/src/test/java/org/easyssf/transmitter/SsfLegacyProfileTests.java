package org.easyssf.transmitter;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfProfile;
import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfEndpointResponse;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONObjectUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A transmitter with a receiver of SSF 1.0 and one of the legacy profile
 * ({@link SsfProfile#SSE_CAEP}): what the legacy receiver gets that looks different, and
 * that the other one notices nothing of it.
 */
class SsfLegacyProfileTests {

    private static final String ISSUER = "https://transmitter.example/tenants/one";

    private static final String LEGACY_POLL = SsfDeliveryMethod.POLL.legacyUri();

    private final SsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();

    private final SsfTransmitter transmitter = transmitter(SsfProfile.SSF_1_0, SsfProfile.SSE_CAEP);

    private final SsfTransmitterEndpoints endpoints = endpoints(this.transmitter);

    SsfLegacyProfileTests() {
        this.registrations.save(ISSUER, SsfReceiverRegistration.builder("legacy").profile(SsfProfile.SSE_CAEP).build());
    }

    private SsfTransmitter transmitter(SsfProfile... profiles) {
        return SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).profiles(profiles).build(), NimbusSsfSetSigner.generate())
            .receiverRegistrationStore(this.registrations)
            .build();
    }

    private static SsfTransmitterEndpoints endpoints(SsfTransmitter transmitter) {
        return new SsfTransmitterEndpoints(transmitter,
                SsfReceiverAuthenticator.anyOf(List.of(new FixedTokenSsfReceiverAuthenticator("legacy", "legacy"),
                        new FixedTokenSsfReceiverAuthenticator("current", "current"))));
    }

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    @Test
    void transmitterThatDoesNotSpeakTheLegacyProfileHasNothingOfIt() {
        try (SsfTransmitter current = transmitter(SsfProfile.SSF_1_0)) {
            SsfTransmitterEndpoints currentEndpoints = endpoints(current);
            URI legacyMetadata = URI.create("https://transmitter.example/.well-known/sse-configuration/tenants/one");
            assertThat(currentEndpoints.handles(legacyMetadata)).isFalse();
            assertThat(currentEndpoints.handle(new SsfEndpointRequest("GET", legacyMetadata, null, null)).status())
                .isEqualTo(404);
            assertThat(current.sseMetadata()).isEmpty();
            // also not for a receiver that is registered with it
            assertThat(call(currentEndpoints, "POST", "/streams", "legacy",
                    Map.of("delivery", Map.of("method", LEGACY_POLL)))
                .status()).isEqualTo(400);
        }
    }

    /**
     * The registration of a receiver may say the drafts where the transmitter does not
     * speak them, one that is kept in a store and outlives a change of the settings for
     * instance. Its SETs are the ones of SSF 1.0: a SET without sub_id is one of the
     * drafts and nothing a transmitter of SSF 1.0 sends.
     */
    @Test
    void transmitterThatDoesNotSpeakTheLegacyProfileSendsNoSetInItsShape() throws Exception {
        try (SsfTransmitter current = transmitter(SsfProfile.SSF_1_0)) {
            SsfTransmitterEndpoints currentEndpoints = endpoints(current);
            SsfEndpointResponse created = call(currentEndpoints, "POST", "/streams", "legacy",
                    Map.of("delivery", Map.of("method", SsfDeliveryMethod.POLL.uri())));
            assertThat(created.status()).as(created.body()).isEqualTo(201);
            current.publish(SsfCaepEvent.of("CaepSessionRevoked", Map.of("event_timestamp", 1798000000L)),
                    SsfSubject.from(SsfSubjectIdentifiers.email("alice@example.com")));
            SsfEndpointResponse polled = call(currentEndpoints, "POST",
                    "/poll/" + JSONObjectUtils.parse(created.body()).get("stream_id"), "legacy", Map.of());
            assertThat(polled.status()).isEqualTo(200);
            List<Map<String, Object>> sets = JSONObjectUtils.getJSONObject(JSONObjectUtils.parse(polled.body()), "sets")
                .values()
                .stream()
                .map((set) -> claims((String) set))
                .toList();
            assertThat(sets).hasSize(1);
            assertThat(sets.get(0)).containsKeys("sub_id", "txn");
            assertThat(event(sets.get(0), "session-revoked")).doesNotContainKey("subject");
        }
    }

    @Test
    void receiverOfSsfDoesNotGetTheNamesOfTheDrafts() {
        SsfEndpointResponse refused = call(this.endpoints, "POST", "/streams", "current",
                Map.of("delivery", Map.of("method", LEGACY_POLL)));
        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.body()).contains("urn:ietf:rfc:8936");
    }

    @Test
    void legacyMetadataIsTheMetadataWithoutWhatTheDraftsDidNotHave() throws Exception {
        SsfEndpointResponse response = this.endpoints.handle(new SsfEndpointRequest("GET",
                URI.create("https://transmitter.example/.well-known/sse-configuration/tenants/one"), null, null));
        assertThat(response.status()).isEqualTo(200);
        Map<String, Object> legacy = JSONObjectUtils.parse(response.body());
        assertThat(legacy).doesNotContainKeys("spec_version", "status_endpoint", "authorization_schemes",
                "default_subjects");
        assertThat(legacy).containsEntry("issuer", ISSUER)
            .containsEntry("jwks_uri", ISSUER + "/jwks")
            .containsEntry("configuration_endpoint", ISSUER + "/streams")
            .containsEntry("verification_endpoint", ISSUER + "/verify")
            .containsEntry("delivery_methods_supported",
                    List.of("https://schemas.openid.net/secevent/risc/delivery-method/push",
                            "https://schemas.openid.net/secevent/risc/delivery-method/poll"));
        // and the metadata of SSF 1.0 is what it was
        Map<String, Object> current = this.transmitter.metadata().claims();
        assertThat(current).containsKeys("spec_version", "status_endpoint", "authorization_schemes", "default_subjects")
            .containsEntry("delivery_methods_supported", List.of("urn:ietf:rfc:8935", "urn:ietf:rfc:8936"));
    }

    @Test
    void legacyReceiverGetsItsStreamAndItsSetsInTheShapeOfTheDrafts() throws Exception {
        // a receiver of the drafts sends what it thinks is its to say; iss and aud are
        // the transmitter's all the same
        SsfEndpointResponse created = call(this.endpoints, "POST", "/streams", "legacy",
                Map.of("iss", "https://somebody.example", "aud", "somebody", "format", "iss_sub", "delivery",
                        Map.of("method", LEGACY_POLL)));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        Map<String, Object> legacyStream = JSONObjectUtils.parse(created.body());
        assertThat(legacyStream).containsEntry("iss", ISSUER).containsEntry("aud", List.of("legacy"));
        // the name it used is the name it gets back
        assertThat(JSONObjectUtils.getJSONObject(legacyStream, "delivery")).containsEntry("method", LEGACY_POLL);
        Map<String, Object> currentStream = JSONObjectUtils.parse(call(this.endpoints, "POST", "/streams", "current",
                Map.of("delivery", Map.of("method", SsfDeliveryMethod.POLL.uri())))
            .body());

        Map<String, Object> userAndSession = SsfSubjectIdentifiers.complex(
                SsfSubjectIdentifiers.issSub("https://idp.example", "alice"), SsfSubjectIdentifiers.opaque("sid-1"));
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", Map.of("event_timestamp", 1798000000L)),
                SsfSubject.from(userAndSession));
        this.transmitter.publish(
                SsfCaepEvent.of("CaepCredentialChange", Map.of("credential_type", "password", "change_type", "update")),
                SsfSubject.from(SsfSubjectIdentifiers.email("alice@example.com")));

        List<Map<String, Object>> legacy = poll("legacy", legacyStream);
        assertThat(legacy).hasSize(2);
        for (Map<String, Object> set : legacy) {
            assertThat(set).doesNotContainKeys("sub_id", "txn").containsEntry("iss", ISSUER).containsKey("jti");
        }
        Map<String, Object> revoked = event(legacy.get(0), "session-revoked");
        assertThat(revoked).containsEntry("event_timestamp", 1798000000L);
        // the members of a complex subject, side by side
        assertThat(JSONObjectUtils.getJSONObject(revoked, "subject")).containsOnlyKeys("user", "session")
            .containsEntry("session", Map.of("format", "opaque", "id", "sid-1"));
        Map<String, Object> changed = event(legacy.get(1), "credential-change");
        assertThat(changed).containsEntry("credential_type", "password");
        // a simple subject is the user
        assertThat(JSONObjectUtils.getJSONObject(changed, "subject")).containsOnlyKeys("user")
            .containsEntry("user", Map.of("format", "email", "email", "alice@example.com"));

        // the receiver of SSF 1.0 got the same events as SSF 1.0 has them
        List<Map<String, Object>> current = poll("current", currentStream);
        assertThat(current).hasSize(2);
        assertThat(current.get(0)).containsKeys("sub_id", "txn");
        assertThat(event(current.get(0), "session-revoked")).doesNotContainKey("subject");
    }

    private List<Map<String, Object>> poll(String receiver, Map<String, Object> stream) throws ParseException {
        SsfEndpointResponse polled = call(this.endpoints, "POST", "/poll/" + stream.get("stream_id"), receiver,
                Map.of());
        assertThat(polled.status()).isEqualTo(200);
        return JSONObjectUtils.getJSONObject(JSONObjectUtils.parse(polled.body()), "sets")
            .values()
            .stream()
            .map((set) -> claims((String) set))
            .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> event(Map<String, Object> set, String type) {
        Map<String, Object> events = (Map<String, Object>) set.get("events");
        return (Map<String, Object>) events.get("https://schemas.openid.net/secevent/caep/event-type/" + type);
    }

    private static Map<String, Object> claims(String set) {
        try {
            return JSONObjectUtils
                .parse(new String(Base64.getUrlDecoder().decode(set.split("\\.")[1]), StandardCharsets.UTF_8));
        }
        catch (ParseException ex) {
            throw new AssertionError(ex);
        }
    }

    private static SsfEndpointResponse call(SsfTransmitterEndpoints endpoints, String method, String path, String token,
            Map<String, Object> body) {
        return endpoints.handle(new SsfEndpointRequest(method, URI.create(ISSUER + path), "Bearer " + token,
                JSONObjectUtils.toJSONString(body)));
    }

    @Test
    void legacyReceiverThatAsksToBePushedToIsPushedTo() throws Exception {
        RecordingSetPusher pusher = new RecordingSetPusher();
        try (SsfTransmitter pushing = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).profiles(SsfProfile.SSF_1_0, SsfProfile.SSE_CAEP).build(),
                    NimbusSsfSetSigner.generate())
            .receiverRegistrationStore(this.registrations)
            .pusher(pusher)
            .pushExecutor(Runnable::run)
            .build()) {
            String legacyPush = SsfDeliveryMethod.PUSH.legacyUri();
            SsfEndpointResponse created = call(endpoints(pushing), "POST", "/streams", "legacy",
                    Map.of("delivery", Map.of("method", legacyPush, "endpoint_url", "https://receiver.example/push")));
            assertThat(created.status()).as(created.body()).isEqualTo(201);
            Map<String, Object> stream = JSONObjectUtils.parse(created.body());
            assertThat(JSONObjectUtils.getJSONObject(stream, "delivery")).containsEntry("method", legacyPush);
            assertThat(pushing.streamAdministrationService()
                .findEventStream((String) stream.get("stream_id"))
                .orElseThrow()
                .isPush()).isTrue();

            pushing.publish(SsfCaepEvent.of("CaepSessionRevoked", Map.of("event_timestamp", 1798000000L)),
                    SsfSubject.from(SsfSubjectIdentifiers.email("alice@example.com")));
            // pushed, not left for a poll nobody makes
            assertThat(pusher.pushes).hasSize(1);
            assertThat(pusher.pushes.get(0).endpoint()).isEqualTo(URI.create("https://receiver.example/push"));
            assertThat(
                    call(endpoints(pushing), "POST", "/poll/" + stream.get("stream_id"), "legacy", Map.of()).status())
                .isEqualTo(404);
        }
    }

}
