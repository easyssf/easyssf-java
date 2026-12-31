package org.easyssf.transmitter;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.auth.oauth2.SsfAuthorizationServerMetadata;
import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.settings.SsfPushEndpointPatterns;
import org.easyssf.transmitter.stream.SsfTransmitterException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * A URL in a message or a log has no query, fragment or user information: a URL of an
 * authorization server or a push endpoint may hold a secret there, and a request of a
 * receiver a token (which RFC 6750, section 2.3 allows a client to try).
 */
class SsfUrlsInMessagesTests {

    @Test
    void authenticationRequestDoesNotPrintIssuerCredentials() {
        String issuer = "https://user:issuer-secret@transmitter.example";
        assertThat(SsfAuthenticationRequest.of(issuer, "Bearer test").toString()).doesNotContain("issuer-secret");
    }

    @Test
    void refusedIssuerOfAnAuthorizationServerIsNamedWithoutItsQuery() {
        for (String issuer : List.of("https://login.example/realm?access_token=s3cr3t",
                "https://login.example/realm#s3cr3t", "ftp://user:s3cr3t@login.example/realm",
                "https:///realm?access_token=s3cr3t", "https://login example/?access_token=s3cr3t")) {
            assertThatIllegalArgumentException().as(issuer)
                .isThrownBy(() -> SsfAuthorizationServerMetadata.checkIssuer(issuer))
                .withMessageNotContaining("s3cr3t");
        }
        assertThatIllegalArgumentException()
            .isThrownBy(
                    () -> SsfAuthorizationServerMetadata.checkIssuer("https://login.example/realm?access_token=s3cr3t"))
            .withMessageContaining("https://login.example/realm (the rest of the URL is left out)");
    }

    @Test
    void refusedPushEndpointPatternIsNamedWithoutItsQuery() {
        for (String pattern : List.of("https://receiver.example/push?token=s3cr3t*",
                "https://user:s3cr3t@receiver.example/push", "https://receiver.example/../push?token=s3cr3t")) {
            assertThatIllegalArgumentException().as(pattern)
                .isThrownBy(() -> SsfPushEndpointPatterns.validate(List.of(pattern)))
                .withMessageNotContaining("s3cr3t");
        }
    }

    @Test
    void requestOfAReceiverIsShownWithoutItsQuery() {
        URI uri = URI.create("https://transmitter.example/streams?stream_id=1&access_token=s3cr3t");
        assertThat(new SsfEndpointRequest("GET", uri, "Bearer s3cr3t-token", null).toString())
            .contains("https://transmitter.example/streams")
            .doesNotContain("s3cr3t");
        assertThat(SsfAuthenticationRequest.builder("https://transmitter.example")
            .method("GET")
            .uri(uri)
            .headers(Map.of("Authorization", "Bearer s3cr3t-token"))
            .build()
            .toString()).contains("https://transmitter.example/streams").doesNotContain("s3cr3t");
    }

    /**
     * A receiver of easyssf shows the error code of a failed stream management request if
     * it is one it knows. The codes of this transmitter are among them, so that the two
     * understand each other.
     */
    @Test
    void errorCodesOfTheEndpointsAreKnownToAReceiverOfEasyssf() {
        for (SsfTransmitterException.Reason reason : SsfTransmitterException.Reason.values()) {
            String code = reason.name().toLowerCase(java.util.Locale.ROOT);
            assertThat(SsfDeliveryProtocol.knownErrorCode(code)).as(code).isEqualTo(code);
        }
        assertThat(SsfDeliveryProtocol.knownErrorCode("not_found")).isEqualTo("not_found");
        assertThat(SsfDeliveryProtocol.knownErrorCode("push-credential-123")).isNull();
        assertThat(SsfDeliveryProtocol.knownErrorCode(42)).isNull();
    }

}
