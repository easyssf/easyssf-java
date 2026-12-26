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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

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
    void doesNotPushWithoutTlsUnlessItIsToldTo() {
        // not to a receiver on the same machine either: where it pushes without TLS is
        // said, and not concluded from its own issuer
        for (String endpoint : new String[] { "http://localhost:9001/ssf/push", "http://127.0.0.1:9001/ssf/push",
                "http://receiver.example/push", "http://127.attacker.example/push", "http://192.168.1.10:9001/push" }) {
            assertThat(createPushStream(this.endpoints, endpoint).status()).as(endpoint).isEqualTo(400);
        }
    }

    @Test
    void pushesWithoutTlsToTheUrlsItIsToldAndToNoOther() {
        try (SsfTransmitter told = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER)
                .insecurePushEndpointPatterns("http://localhost:9001/ssf/*")
                .build(), NimbusSsfSetSigner.generate())
            .pusher(new RecordingSetPusher())
            .build()) {
            SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(told,
                    new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
            for (String endpoint : new String[] { "http://localhost:9002/ssf/push", "http://localhost:9001/other",
                    "http://localhost.attacker.example:9001/ssf/push", "http://localhost:9001/ssf/../admin",
                    "http://user@localhost:9001/ssf/push" }) {
                assertThat(createPushStream(endpoints, endpoint).status()).as(endpoint).isEqualTo(400);
            }
            assertThat(createPushStream(endpoints, "http://localhost:9001/ssf/push").status()).isEqualTo(201);
        }
    }

    @Test
    void pushesWithoutTlsAnywhereIfItIsToldSo() {
        // for development, with a receiver in a container for instance
        SsfTransmitterSettings anywhere = SsfTransmitterSettings.builder("https://transmitter.example")
            .insecurePushEndpointPatterns("http://*")
            .build();
        assertThat(anywhere.allowsPushEndpoint(URI.create("http://host.docker.internal:8082/ssf/push"))).isTrue();
        assertThat(anywhere.allowsPushEndpoint(URI.create("https://receiver.example/ssf/push"))).isTrue();
        assertThat(anywhere.allowsPushEndpoint(URI.create("ftp://receiver.example/ssf/push"))).isFalse();
        // and by default over https only
        SsfTransmitterSettings settings = SsfTransmitterSettings.builder("https://transmitter.example").build();
        assertThat(settings.insecurePushEndpointPatterns()).isEmpty();
        assertThat(settings.allowsPushEndpoint(URI.create("http://localhost:9001/ssf/push"))).isFalse();
    }

    @Test
    void patternForUrlsWithTlsIsNoneForInsecureOnes() {
        assertThatIllegalArgumentException().isThrownBy(() -> SsfTransmitterSettings.builder(ISSUER)
            .insecurePushEndpointPatterns("https://receiver.example/*"));
        assertThatIllegalArgumentException().isThrownBy(
                () -> SsfTransmitterSettings.builder(ISSUER).insecurePushEndpointPatterns("http://*.example/*"));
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

    private static SsfEndpointResponse createPushStream(SsfTransmitterEndpoints endpoints, String endpointUrl) {
        return endpoints.handle(new SsfEndpointRequest("POST", URI.create(ISSUER + "/streams"), "Bearer token",
                JSONObjectUtils.toJSONString(Map.of("delivery",
                        Map.of("method", SsfDeliveryMethod.PUSH.uri(), "endpoint_url", endpointUrl)))));
    }

}
