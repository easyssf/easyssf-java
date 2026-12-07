package org.easyssf.receiver.transmitter;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.easyssf.receiver.http.ScriptedSsfHttpClient;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ClientCredentialsSsfTransmitterTokenProviderTests {

    private static final String TOKEN_RESPONSE = "{\"access_token\":\"t-%d\",\"token_type\":\"Bearer\",\"expires_in\":300}";

    private static final URI TOKEN_URI = URI.create("https://idp.example/token");

    private final ScriptedSsfHttpClient http = new ScriptedSsfHttpClient();

    private final MutableClock clock = new MutableClock(Instant.parse("2026-10-03T10:00:00Z"));

    private final ClientCredentialsSsfTransmitterTokenProvider provider = new ClientCredentialsSsfTransmitterTokenProvider(
            this.http, TOKEN_URI, "receiver", "secret");

    ClientCredentialsSsfTransmitterTokenProviderTests() {
        this.provider.setClock(this.clock);
    }

    @Test
    void sendsTheGrantWithScopesAndAdditionalParameters() {
        this.provider.setScopes(List.of("ssf.read", "ssf.manage"));
        this.provider.setAdditionalParameters(Map.of("audience", "https://tr.example", "grant_type", "ignored"));
        this.http.respond(200, TOKEN_RESPONSE.formatted(1));
        assertThat(this.provider.getAccessToken()).isEqualTo("t-1");
        String body = this.http.requests().get(0).body();
        assertThat(body).contains("grant_type=client_credentials")
            .contains("scope=ssf.read+ssf.manage")
            .contains("audience=https%3A%2F%2Ftr.example")
            .doesNotContain("grant_type=ignored");
        assertThat(this.http.requests().get(0).headers()).containsKey("Authorization");
    }

    @Test
    void clientWithoutCertificateAuthenticationNeedsItsSecret() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new ClientCredentialsSsfTransmitterTokenProvider(this.http, TOKEN_URI, "receiver", null))
            .withMessageContaining("clientSecret");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ClientCredentialsSsfTransmitterTokenProvider.withTlsClientAuthentication(this.http,
                    TOKEN_URI, " "))
            .withMessageContaining("clientId");
    }

    @Test
    void clientAuthenticatingWithItsCertificateSendsItsIdAndNoSecret() {
        ClientCredentialsSsfTransmitterTokenProvider mtls = ClientCredentialsSsfTransmitterTokenProvider
            .withTlsClientAuthentication(this.http, TOKEN_URI, "receiver");
        // the secret methods do not apply, whatever is asked for
        mtls.setAuthenticateWithRequestBody(true);
        mtls.setScopes(List.of("ssf.read"));
        this.http.respond(200, TOKEN_RESPONSE.formatted(1));
        assertThat(mtls.getAccessToken()).isEqualTo("t-1");
        // RFC 8705, section 2: client_id in the request, the certificate in the handshake
        assertThat(this.http.requests().get(0).body())
            .isEqualTo("grant_type=client_credentials&scope=ssf.read&client_id=receiver");
        assertThat(this.http.requests().get(0).headers()).doesNotContainKey("Authorization");
    }

    @Test
    void renewsTheTokenAheadOfItsExpiryByTheSafetyWindow() {
        this.http.respond(200, TOKEN_RESPONSE.formatted(1)).respond(200, TOKEN_RESPONSE.formatted(2));
        assertThat(this.provider.getAccessToken()).isEqualTo("t-1");
        // 300s lifetime, 30s default window: renewed after 270s
        this.clock.advance(Duration.ofSeconds(269));
        assertThat(this.provider.getAccessToken()).isEqualTo("t-1");
        this.clock.advance(Duration.ofSeconds(2));
        assertThat(this.provider.getAccessToken()).isEqualTo("t-2");
        assertThat(this.http.requests()).hasSize(2);
    }

    @Test
    void safetyWindowIsConfigurableButAtMostAQuarterOfTheLifetime() {
        this.provider.setExpirySafetyWindow(Duration.ofSeconds(100));
        this.http.respond(200, TOKEN_RESPONSE.formatted(1)).respond(200, TOKEN_RESPONSE.formatted(2));
        this.provider.getAccessToken();
        // a quarter of 300s is 75s: renewed after 225s, not after 200s
        this.clock.advance(Duration.ofSeconds(224));
        assertThat(this.provider.getAccessToken()).isEqualTo("t-1");
        this.clock.advance(Duration.ofSeconds(2));
        assertThat(this.provider.getAccessToken()).isEqualTo("t-2");
    }

    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            this.now = this.now.plus(duration);
        }

        @Override
        public Instant instant() {
            return this.now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

    }

}
