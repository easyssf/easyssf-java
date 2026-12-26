package org.easyssf.transmitter;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfEndpointResponse;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfPushEndpointPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONObjectUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a receiver may do with read access and what needs more (CAEP Interoperability
 * Profile 1.0, section 2.7). The three tokens are the same receiver with three kinds of
 * credentials, as a client has with access tokens of different scopes.
 */
class SsfReceiverAccessTests {

    private static final String ISSUER = "https://transmitter.example";

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
        .build();

    private final SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(this.transmitter,
            SsfReceiverAuthenticator
                .anyOf(List.of(new FixedTokenSsfReceiverAuthenticator("receiver", "manage", SsfReceiverAccess.MANAGE),
                        new FixedTokenSsfReceiverAuthenticator("receiver", "read", SsfReceiverAccess.READ),
                        new FixedTokenSsfReceiverAuthenticator("receiver", "none", SsfReceiverAccess.NONE))));

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    @Test
    void readAccessDoesNotChangeAnything() {
        String streamId = createStream();
        Map<String, Object> stream = Map.of("stream_id", streamId);
        assertForbidden(call("POST", "/streams", "read", Map.of("delivery", Map.of("method", "urn:ietf:rfc:8936"))));
        assertForbidden(
                call("PATCH", "/streams", "read", Map.of("stream_id", streamId, "description", "set-by-the-reader")));
        assertForbidden(call("PUT", "/streams", "read", stream));
        assertForbidden(call("DELETE", "/streams?stream_id=" + streamId, "read", null));
        assertForbidden(call("POST", "/status", "read", Map.of("stream_id", streamId, "status", "disabled")));
        assertForbidden(call("POST", "/subjects:add", "read",
                Map.of("stream_id", streamId, "subject", Map.of("format", "email", "email", "a@example.com"))));
        assertForbidden(call("POST", "/subjects:remove", "read",
                Map.of("stream_id", streamId, "subject", Map.of("format", "email", "email", "a@example.com"))));
        assertForbidden(call("POST", "/verify", "read", stream));

        // nothing of it happened
        assertThat(call("GET", "/streams?stream_id=" + streamId, "manage", null).body())
            .doesNotContain("set-by-the-reader");
        assertThat(call("GET", "/status?stream_id=" + streamId, "manage", null).body()).contains("\"enabled\"");
    }

    @Test
    void credentialsForSomethingElseAreForbiddenAndNotUnknown() {
        String streamId = createStream();
        assertForbidden(call("GET", "/streams", "none", null));
        assertForbidden(call("GET", "/status?stream_id=" + streamId, "none", null));
        assertForbidden(call("POST", "/poll/" + streamId, "none", Map.of()));
        // credentials nobody knows stay a 401
        SsfEndpointResponse unknown = call("GET", "/streams", "unknown", null);
        assertThat(unknown.status()).isEqualTo(401);
        assertThat(unknown.headers()).containsEntry("WWW-Authenticate", "Bearer error=\"invalid_token\"");
    }

    @Test
    void readAccessReadsConfigurationAndStatusAndPolls() {
        String streamId = createStream();
        assertThat(call("GET", "/streams", "read", null).status()).isEqualTo(200);
        assertThat(call("GET", "/streams?stream_id=" + streamId, "read", null).status()).isEqualTo(200);
        assertThat(call("GET", "/status?stream_id=" + streamId, "read", null).status()).isEqualTo(200);
        assertThat(call("POST", "/poll/" + streamId, "read", Map.of()).status()).isEqualTo(200);
    }

    @Test
    void transmitterPushesOnlyWhereTheReceiverIsRegisteredFor() {
        SsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("receiver")
                    .pushEndpointPatterns("https://receiver.example/ssf/*")
                    .build());
        try (SsfTransmitter limited = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .receiverRegistrationStore(registrations)
            .pusher(new RecordingSetPusher())
            .build()) {
            SsfTransmitterEndpoints limitedEndpoints = new SsfTransmitterEndpoints(limited,
                    new FixedTokenSsfReceiverAuthenticator("receiver", "manage"));
            SsfEndpointResponse elsewhere = limitedEndpoints
                .handle(new SsfEndpointRequest("POST", URI.create(ISSUER + "/streams"), "Bearer manage",
                        JSONObjectUtils.toJSONString(Map.of("delivery", Map.of("method", SsfDeliveryMethod.PUSH.uri(),
                                "endpoint_url", "https://evil.example/push")))));
            assertThat(elsewhere.status()).isEqualTo(400);
            assertThat(elsewhere.body()).contains("endpoint_url");
            SsfEndpointResponse created = limitedEndpoints
                .handle(new SsfEndpointRequest("POST", URI.create(ISSUER + "/streams"), "Bearer manage",
                        JSONObjectUtils.toJSONString(Map.of("delivery", Map.of("method", SsfDeliveryMethod.PUSH.uri(),
                                "endpoint_url", "https://receiver.example/ssf/push")))));
            assertThat(created.status()).isEqualTo(201);
            // and a stream that is there cannot be moved elsewhere either
            String streamId = created.body().replaceAll(".*\"stream_id\":\"([^\"]+)\".*", "$1");
            SsfEndpointResponse moved = limitedEndpoints
                .handle(new SsfEndpointRequest("PATCH", URI.create(ISSUER + "/streams"), "Bearer manage",
                        JSONObjectUtils.toJSONString(Map.of("stream_id", streamId, "delivery", Map.of("method",
                                SsfDeliveryMethod.PUSH.uri(), "endpoint_url", "https://evil.example/push")))));
            assertThat(moved.status()).isEqualTo(400);
        }
    }

    @Test
    void policyOfTheApplicationSaysWhereTheTransmitterPushesForAReceiver() {
        SsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("receiver")
                    .pushEndpointPatterns("https://*")
                    .attributes(Map.of("domain", "receiver.example"))
                    .build());
        List<SsfPushEndpointPolicy.Context> asked = new ArrayList<>();
        // the rules of the library, and the host the application knows the receiver by
        SsfPushEndpointPolicy policy = SsfPushEndpointPolicy.standard().and((endpointUrl, context) -> {
            asked.add(context);
            Object domain = context.registration().orElseThrow().attributes().get("domain");
            return endpointUrl.getHost().equals(domain) ? Optional.empty()
                    : Optional.of("delivery.endpoint_url is not a host of this receiver");
        });
        try (SsfTransmitter limited = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .receiverRegistrationStore(registrations)
            .pushEndpointPolicy(policy)
            .pusher(new RecordingSetPusher())
            .build()) {
            SsfTransmitterEndpoints limitedEndpoints = new SsfTransmitterEndpoints(limited,
                    new FixedTokenSsfReceiverAuthenticator("receiver", "manage"));
            SsfEndpointResponse elsewhere = limitedEndpoints
                .handle(new SsfEndpointRequest("POST", URI.create(ISSUER + "/streams"), "Bearer manage",
                        JSONObjectUtils.toJSONString(Map.of("delivery", Map.of("method", SsfDeliveryMethod.PUSH.uri(),
                                "endpoint_url", "https://evil.example/push")))));
            assertThat(elsewhere.status()).isEqualTo(400);
            assertThat(elsewhere.body()).contains("not a host of this receiver");
            assertThat(asked).hasSize(1);
            assertThat(asked.get(0).receiver()).isEqualTo("receiver");
            assertThat(asked.get(0).settings().issuer()).isEqualTo(ISSUER);

            // what the library refuses is not asked of the application at all
            SsfEndpointResponse plain = limitedEndpoints
                .handle(new SsfEndpointRequest("POST", URI.create(ISSUER + "/streams"), "Bearer manage",
                        JSONObjectUtils.toJSONString(Map.of("delivery", Map.of("method", SsfDeliveryMethod.PUSH.uri(),
                                "endpoint_url", "http://receiver.example/push")))));
            assertThat(plain.status()).isEqualTo(400);
            assertThat(asked).hasSize(1);

            SsfEndpointResponse created = limitedEndpoints
                .handle(new SsfEndpointRequest("POST", URI.create(ISSUER + "/streams"), "Bearer manage",
                        JSONObjectUtils.toJSONString(Map.of("delivery", Map.of("method", SsfDeliveryMethod.PUSH.uri(),
                                "endpoint_url", "https://receiver.example/push")))));
            assertThat(created.status()).isEqualTo(201);
            assertThat(asked).hasSize(2);
        }
    }

    @Test
    void receiverGetsNoMoreEventsAndDeliveryMethodsThanItIsAllowed() {
        SsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("auditor")
                    .events("CaepCredentialChange")
                    .deliveryMethods(SsfDeliveryMethod.POLL)
                    .audience("https://audit.example")
                    .attributes(Map.of("contact", "audit@example.com"))
                    .build());
        // a receiver of that name at another transmitter is another receiver
        registrations.save("https://other.example", SsfReceiverRegistration.builder("other").events().build());
        try (SsfTransmitter limited = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER)
                .eventsSupported("CaepSessionRevoked", "CaepCredentialChange")
                .build(), NimbusSsfSetSigner.generate())
            .receiverRegistrationStore(registrations)
            .pusher(new RecordingSetPusher())
            .build()) {
            SsfTransmitterEndpoints limitedEndpoints = new SsfTransmitterEndpoints(limited,
                    SsfReceiverAuthenticator.anyOf(List.of(new FixedTokenSsfReceiverAuthenticator("auditor", "audit"),
                            new FixedTokenSsfReceiverAuthenticator("other", "other"))));
            Map<String, Object> push = Map.of("delivery",
                    Map.of("method", SsfDeliveryMethod.PUSH.uri(), "endpoint_url", "https://receiver.example/push"));
            // the method the transmitter offers, but not to this receiver
            SsfEndpointResponse refused = limitedEndpoints.handle(new SsfEndpointRequest("POST",
                    URI.create(ISSUER + "/streams"), "Bearer audit", JSONObjectUtils.toJSONString(push)));
            assertThat(refused.status()).isEqualTo(400);
            assertThat(refused.body()).contains("urn:ietf:rfc:8936").doesNotContain("urn:ietf:rfc:8935");

            // asks for both events, gets the one it is allowed
            Map<String, Object> poll = Map.of("delivery", Map.of("method", SsfDeliveryMethod.POLL.uri()),
                    "events_requested", List.of("https://schemas.openid.net/secevent/caep/event-type/session-revoked",
                            "https://schemas.openid.net/secevent/caep/event-type/credential-change"));
            SsfEndpointResponse created = limitedEndpoints.handle(new SsfEndpointRequest("POST",
                    URI.create(ISSUER + "/streams"), "Bearer audit", JSONObjectUtils.toJSONString(poll)));
            assertThat(created.status()).isEqualTo(201);
            assertThat(created.body()).contains("credential-change").doesNotContain("session-revoked\"]");
            assertThat(created.body()).contains("\"aud\":[\"https://audit.example\"]")
                .contains(
                        "\"events_supported\":[\"https://schemas.openid.net/secevent/caep/event-type/credential-change\"]");
            assertThat(limited.receiverRegistration("auditor").orElseThrow().attributes()).containsEntry("contact",
                    "audit@example.com");

            // a receiver nothing is said about gets what the transmitter has
            assertThat(limitedEndpoints
                .handle(new SsfEndpointRequest("POST", URI.create(ISSUER + "/streams"), "Bearer other",
                        JSONObjectUtils.toJSONString(push)))
                .status()).isEqualTo(201);
            assertThat(limited.receiverRegistration("other")).isEmpty();
        }
    }

    private String createStream() {
        SsfEndpointResponse created = call("POST", "/streams", "manage",
                Map.of("delivery", Map.of("method", SsfDeliveryMethod.POLL.uri())));
        assertThat(created.status()).isEqualTo(201);
        return created.body().replaceAll(".*\"stream_id\":\"([^\"]+)\".*", "$1");
    }

    private static void assertForbidden(SsfEndpointResponse response) {
        assertThat(response.status()).isEqualTo(403);
        // RFC 6750, section 3.1
        assertThat(response.headers()).containsEntry("WWW-Authenticate", "Bearer error=\"insufficient_scope\"");
        assertThat(response.body()).isNull();
    }

    private SsfEndpointResponse call(String method, String path, String token, Map<String, Object> body) {
        return this.endpoints.handle(new SsfEndpointRequest(method, URI.create(ISSUER + path), "Bearer " + token,
                (body != null) ? JSONObjectUtils.toJSONString(body) : null));
    }

}
