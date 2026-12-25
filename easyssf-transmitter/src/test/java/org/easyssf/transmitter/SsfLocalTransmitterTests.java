package org.easyssf.transmitter;

import java.net.URI;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfEndpointResponse;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONObjectUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A transmitter on the machine of a developer, whose issuer is an http URL of a loopback
 * address: what it may do without TLS, and what not.
 */
class SsfLocalTransmitterTests {

    private static final String ISSUER = "http://localhost:9000";

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
        .pusher(new RecordingSetPusher())
        .build();

    private final SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(this.transmitter,
            new FixedTokenSsfReceiverAuthenticator("receiver", "token"));

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    @Test
    void doesNotPushWithoutTlsToAnotherMachine() {
        for (String endpoint : new String[] { "http://receiver.example/push", "http://127.attacker.example/push",
                "http://192.168.1.10:9001/push" }) {
            assertThat(createPushStream(endpoint).status()).as(endpoint).isEqualTo(400);
        }
    }

    @Test
    void isNotReachedUnderAnotherHost() {
        assertThat(this.endpoints.handles(URI.create("http://idp.example:9000/streams"))).isFalse();
        assertThat(this.endpoints.handles(URI.create("http://localhost:9001/streams"))).isFalse();
    }

    @Test
    void publishesItsEndpointsWithoutTls() {
        assertThat(this.endpoints.handles(URI.create(ISSUER + "/streams"))).isTrue();
        SsfEndpointResponse metadata = this.endpoints.handle(new SsfEndpointRequest("GET",
                URI.create(ISSUER + SsfTransmitterEndpoints.WELL_KNOWN_PATH), null, null));
        assertThat(metadata.status()).isEqualTo(200);
        assertThat(metadata.body()).contains("\"jwks_uri\":\"http://localhost:9000/jwks\"");
    }

    @Test
    void pushesWithoutTlsToAReceiverOnTheSameMachine() {
        assertThat(createPushStream("http://localhost:9001/ssf/push").status()).isEqualTo(201);
    }

    private SsfEndpointResponse createPushStream(String endpointUrl) {
        return this.endpoints.handle(new SsfEndpointRequest("POST", URI.create(ISSUER + "/streams"), "Bearer token",
                JSONObjectUtils.toJSONString(Map.of("delivery",
                        Map.of("method", SsfDeliveryMethod.PUSH.uri(), "endpoint_url", endpointUrl)))));
    }

}
