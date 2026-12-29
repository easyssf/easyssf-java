package org.easyssf.transmitter;

import java.net.URI;

import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.registry.SsfTransmitters;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONObjectUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The metadata of issuers whose paths differ in how a colon is written: each is found by
 * its own path, as it was sent.
 */
class SsfTransmitterMetadataPathTests {

    private static final String ORIGIN = "https://transmitter.example";
    private static final String ISSUER = ORIGIN + "/tenants/team%3Aone";

    @Test
    void metadataPathOfAnIssuerWithAnEncodedColonRoundTrips() {
        try (var tx = transmitter(ISSUER)) {
            var endpoints = new SsfTransmitterEndpoints(tx,
                    new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
            var uri = URI.create(ORIGIN + SsfTransmitterEndpoints.metadataPath(ISSUER));
            assertThat(endpoints.handle(new SsfEndpointRequest("GET", uri, null, null)).status()).isEqualTo(200);
        }
    }

    @Test
    void metadataNamesTheRequestedIssuerEvenWhenBothSpellingsAreRegistered() throws Exception {
        try (var tx = transmitter(ISSUER); var other = transmitter(ORIGIN + "/tenants/team:one")) {
            var endpoints = new SsfTransmitterEndpoints(SsfTransmitters.of(tx, other),
                    new FixedTokenSsfReceiverAuthenticator("receiver", "token"));
            var uri = URI.create(ORIGIN + SsfTransmitterEndpoints.metadataPath(ISSUER));
            var response = endpoints.handle(new SsfEndpointRequest("GET", uri, null, null));
            assertThat(response.status()).isEqualTo(200);
            assertThat(JSONObjectUtils.parse(response.body()).get("issuer")).isEqualTo(ISSUER);
        }
    }

    private SsfTransmitter transmitter(String issuer) {
        return SsfTransmitter.builder(SsfTransmitterSettings.builder(issuer).build(), NimbusSsfSetSigner.generate())
            .build();
    }
}
