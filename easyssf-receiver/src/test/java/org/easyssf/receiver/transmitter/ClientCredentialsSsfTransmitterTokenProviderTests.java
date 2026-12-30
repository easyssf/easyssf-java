package org.easyssf.receiver.transmitter;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.support.SsfUris;
import org.easyssf.receiver.http.ScriptedSsfHttpClient;
import org.easyssf.test.TestTlsIdentity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.entry;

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

    /**
     * The message of a token request that failed is what a poll that needed the token
     * fails with, and what the health of an application shows.
     */
    @Test
    void failedTokenRequestDoesNotNameTheQueryOfTheTokenEndpoint() {
        URI withKey = URI.create("https://user:pw0rd@auth.example/token?key=token-secret");
        ClientCredentialsSsfTransmitterTokenProvider provider = new ClientCredentialsSsfTransmitterTokenProvider(
                this.http, withKey, "receiver", "secret");
        this.http.respond(503, "").respond(200, "{}");
        for (int i = 0; i < 2; i++) {
            assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(provider::getAccessToken)
                .satisfies((ex) -> assertThat(SsfUris.describe(ex)).contains("https://auth.example/token")
                    .doesNotContain("token-secret", "pw0rd"));
        }
    }

    @Test
    void basicCredentialsAreFormEncodedBeforeTheyAreJoined() {
        // RFC 6749, section 2.3.1: a server that decodes them would otherwise read
        // another secret
        ClientCredentialsSsfTransmitterTokenProvider provider = new ClientCredentialsSsfTransmitterTokenProvider(
                this.http, TOKEN_URI, "urn:receiver one", "a+b%2Fc:d");
        this.http.respond(200, TOKEN_RESPONSE.formatted(1));
        provider.getAccessToken();
        String authorization = this.http.requests().get(0).headers().get("Authorization");
        assertThat(new String(Base64.getDecoder().decode(authorization.substring("Basic ".length())),
                StandardCharsets.UTF_8))
            .isEqualTo("urn%3Areceiver+one:a%2Bb%252Fc%3Ad");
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
    void privateKeyJwtNeedsAKeyAndAnAlgorithmThatFitsIt() throws Exception {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ClientCredentialsSsfTransmitterTokenProvider.withPrivateKeyJwt(this.http, TOKEN_URI,
                    "receiver", null, null))
            .withMessageContaining("privateKey");
        PrivateKey ed25519 = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> ClientCredentialsSsfTransmitterTokenProvider.withPrivateKeyJwt(this.http, TOKEN_URI,
                    "receiver", ed25519, null))
            .withMessageContaining("RSA key or an EC key");
        ClientCredentialsSsfTransmitterTokenProvider ec = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(this.http, TOKEN_URI, "receiver", keyPair("EC", 256).getPrivate(), null);
        assertThatIllegalArgumentException().isThrownBy(() -> ec.setClientAssertionAlgorithm("RS256"))
            .withMessageContaining("does not fit");
        assertThatIllegalArgumentException().isThrownBy(() -> ec.setClientAssertionAlgorithm("ES384"))
            .withMessageContaining("does not fit");
        // only a client with a key signs
        assertThatIllegalArgumentException().isThrownBy(() -> this.provider.setClientAssertionAlgorithm("RS256"))
            .withMessageContaining("private_key_jwt");
    }

    @Test
    void privateKeyJwtSendsANewSignedAssertionWithEveryTokenRequest() throws Exception {
        KeyPair keyPair = keyPair("RSA", 2048);
        ClientCredentialsSsfTransmitterTokenProvider privateKeyJwt = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(this.http, TOKEN_URI, "receiver", keyPair.getPrivate(), "key-1");
        privateKeyJwt.setClock(this.clock);
        this.http.respond(200, TOKEN_RESPONSE.formatted(1)).respond(200, TOKEN_RESPONSE.formatted(2));
        assertThat(privateKeyJwt.getAccessToken()).isEqualTo("t-1");
        privateKeyJwt.invalidate();
        assertThat(privateKeyJwt.getAccessToken()).isEqualTo("t-2");

        Map<String, String> form = form(this.http.requests().get(0).body());
        assertThat(this.http.requests().get(0).headers()).doesNotContainKey("Authorization");
        assertThat(form).containsEntry("grant_type", "client_credentials")
            .containsEntry("client_id", "receiver")
            .containsEntry("client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer")
            .doesNotContainKey("client_secret");
        SignedJWT assertion = SignedJWT.parse(form.get("client_assertion"));
        assertThat(assertion.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(assertion.getHeader().getKeyID()).isEqualTo("key-1");
        assertThat(assertion.getHeader().getType()).isEqualTo(JOSEObjectType.JWT);
        assertThat(assertion.getHeader().getX509CertSHA256Thumbprint()).isNull();
        assertThat(assertion.verify(new RSASSAVerifier((RSAPublicKey) keyPair.getPublic()))).isTrue();
        // RFC 7523, section 3
        JWTClaimsSet claims = assertion.getJWTClaimsSet();
        assertThat(claims.getIssuer()).isEqualTo("receiver");
        assertThat(claims.getSubject()).isEqualTo("receiver");
        assertThat(claims.getAudience()).containsExactly(TOKEN_URI.toString());
        assertThat(claims.getIssueTime()).isEqualTo(Date.from(this.clock.instant()));
        assertThat(claims.getNotBeforeTime()).isEqualTo(Date.from(this.clock.instant()));
        assertThat(claims.getExpirationTime()).isEqualTo(Date.from(this.clock.instant().plusSeconds(60)));
        assertThat(claims.getJWTID()).isNotBlank()
            .isNotEqualTo(SignedJWT.parse(form(this.http.requests().get(1).body()).get("client_assertion"))
                .getJWTClaimsSet()
                .getJWTID());
    }

    @Test
    void certificateOfTheClientAssertionHasToBeTheOneOfTheKey(@TempDir Path directory) throws Exception {
        TestTlsIdentity receiver = TestTlsIdentity.create(directory, "receiver");
        TestTlsIdentity other = TestTlsIdentity.create(directory, "other");
        ClientCredentialsSsfTransmitterTokenProvider ec = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(this.http, TOKEN_URI, "receiver", receiver.privateKey(), null);
        assertThatIllegalArgumentException().isThrownBy(() -> ec.setClientAssertionCertificate(other.certificate()))
            .withMessageContaining("CN=other")
            .withMessageContaining("not the one of the private key");
        // a certificate for a key of another type
        ClientCredentialsSsfTransmitterTokenProvider rsa = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(this.http, TOKEN_URI, "receiver", keyPair("RSA", 2048).getPrivate(), null);
        assertThatIllegalArgumentException().isThrownBy(() -> rsa.setClientAssertionCertificate(receiver.certificate()))
            .withMessageContaining("not the one of the private key");
        assertThatIllegalArgumentException()
            .isThrownBy(
                    () -> new ClientCredentialsSsfTransmitterTokenProvider(this.http, TOKEN_URI, "receiver", "secret")
                        .setClientAssertionCertificate(receiver.certificate()))
            .withMessageContaining("private_key_jwt");
    }

    @Test
    void privateKeyJwtNamesTheCertificateOfItsKeyByItsThumbprint(@TempDir Path directory) throws Exception {
        TestTlsIdentity receiver = TestTlsIdentity.create(directory, "receiver");
        ClientCredentialsSsfTransmitterTokenProvider privateKeyJwt = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(this.http, TOKEN_URI, "receiver", receiver.privateKey(), "key-1");
        privateKeyJwt.setClientAssertionCertificate(receiver.certificate());
        this.http.respond(200, TOKEN_RESPONSE.formatted(1)).respond(200, TOKEN_RESPONSE.formatted(2));
        assertThat(privateKeyJwt.getAccessToken()).isEqualTo("t-1");

        SignedJWT assertion = SignedJWT.parse(form(this.http.requests().get(0).body()).get("client_assertion"));
        // RFC 7515, section 4.1.8: the SHA-256 digest of the DER encoding, base64url
        String thumbprint = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(receiver.certificate().getEncoded()));
        assertThat(assertion.getHeader().toJSONObject()).containsEntry("x5t#S256", thumbprint)
            .containsEntry("typ", "JWT")
            .containsEntry("kid", "key-1")
            .containsEntry("alg", "ES384");
        assertThat(assertion.verify(new ECDSAVerifier((ECPublicKey) receiver.certificate().getPublicKey()))).isTrue();

        // and no longer, once it is taken back
        privateKeyJwt.setClientAssertionCertificate(null);
        privateKeyJwt.invalidate();
        assertThat(privateKeyJwt.getAccessToken()).isEqualTo("t-2");
        assertThat(SignedJWT.parse(form(this.http.requests().get(1).body()).get("client_assertion"))
            .getHeader()
            .toJSONObject()).doesNotContainKey("x5t#S256");
    }

    @Test
    void privateKeyJwtAlgorithmFollowsTheKeyAndAudienceAndAlgorithmAreConfigurable() throws Exception {
        KeyPair ec = keyPair("EC", 384);
        ClientCredentialsSsfTransmitterTokenProvider withEcKey = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(this.http, TOKEN_URI, "receiver", ec.getPrivate(), null);
        withEcKey.setClientAssertionAudience("https://idp.example");
        this.http.respond(200, TOKEN_RESPONSE.formatted(1));
        withEcKey.getAccessToken();
        SignedJWT assertion = SignedJWT.parse(form(this.http.requests().get(0).body()).get("client_assertion"));
        assertThat(assertion.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.ES384);
        assertThat(assertion.getHeader().getKeyID()).isNull();
        assertThat(assertion.verify(new ECDSAVerifier((ECPublicKey) ec.getPublic()))).isTrue();
        assertThat(assertion.getJWTClaimsSet().getAudience()).containsExactly("https://idp.example");

        KeyPair rsa = keyPair("RSA", 2048);
        ClientCredentialsSsfTransmitterTokenProvider withPss = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(this.http, TOKEN_URI, "receiver", rsa.getPrivate(), null);
        withPss.setClientAssertionAlgorithm("PS256");
        this.http.respond(200, TOKEN_RESPONSE.formatted(2));
        withPss.getAccessToken();
        assertion = SignedJWT.parse(form(this.http.requests().get(1).body()).get("client_assertion"));
        assertThat(assertion.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.PS256);
        assertThat(assertion.verify(new RSASSAVerifier((RSAPublicKey) rsa.getPublic()))).isTrue();
    }

    @Test
    void failsWithoutClientAssertionAndAsksForItAgain(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("token");
        ClientCredentialsSsfTransmitterTokenProvider federated = ClientCredentialsSsfTransmitterTokenProvider
            .withClientAssertion(this.http, TOKEN_URI, "receiver", new FileSsfClientAssertionProvider(file));
        // no file yet, an empty one, a provider without an assertion: no token request
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(federated::getAccessToken)
            .withMessageContaining("client assertion")
            .withRootCauseInstanceOf(IOException.class);
        Files.writeString(file, " \n");
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(federated::getAccessToken)
            .havingCause()
            .withMessageContaining("is empty");
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class)
            .isThrownBy(() -> ClientCredentialsSsfTransmitterTokenProvider
                .withClientAssertion(this.http, TOKEN_URI, "receiver", () -> null)
                .getAccessToken());
        assertThat(this.http.requests()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> ClientCredentialsSsfTransmitterTokenProvider
            .withClientAssertion(this.http, TOKEN_URI, "receiver", null));

        Files.writeString(file, "header.claims.signature\n");
        this.http.respond(200, TOKEN_RESPONSE.formatted(1));
        assertThat(federated.getAccessToken()).isEqualTo("t-1");
    }

    @Test
    void clientAssertionIsReadFromTheFileForEveryTokenRequest(@TempDir Path directory) throws Exception {
        Path file = Files.writeString(directory.resolve("token"), "first.jwt.assertion\n");
        ClientCredentialsSsfTransmitterTokenProvider federated = ClientCredentialsSsfTransmitterTokenProvider
            .withClientAssertion(this.http, TOKEN_URI, null, new FileSsfClientAssertionProvider(file));
        this.http.respond(200, TOKEN_RESPONSE.formatted(1)).respond(200, TOKEN_RESPONSE.formatted(2));
        assertThat(federated.getAccessToken()).isEqualTo("t-1");
        // the platform replaced the token
        Files.writeString(file, "second.jwt.assertion");
        federated.invalidate();
        assertThat(federated.getAccessToken()).isEqualTo("t-2");

        // RFC 7523, section 2.2; no client id was given, so none is sent
        assertThat(this.http.requests().get(0).headers()).doesNotContainKey("Authorization");
        assertThat(form(this.http.requests().get(0).body())).containsOnly(entry("grant_type", "client_credentials"),
                entry("client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer"),
                entry("client_assertion", "first.jwt.assertion"));
        assertThat(form(this.http.requests().get(1).body())).containsEntry("client_assertion", "second.jwt.assertion");
    }

    @Test
    void clientAssertionOfAProviderIsSentWithTheClientId() {
        ClientCredentialsSsfTransmitterTokenProvider federated = ClientCredentialsSsfTransmitterTokenProvider
            .withClientAssertion(this.http, TOKEN_URI, "receiver", () -> "a.b.c");
        this.http.respond(200, TOKEN_RESPONSE.formatted(1));
        federated.getAccessToken();
        assertThat(form(this.http.requests().get(0).body())).containsEntry("client_id", "receiver")
            .containsEntry("client_assertion", "a.b.c")
            .doesNotContainKey("client_secret");
    }

    private static KeyPair keyPair(String algorithm, int size) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
        generator.initialize(size);
        return generator.generateKeyPair();
    }

    private static Map<String, String> form(String body) {
        Map<String, String> form = new LinkedHashMap<>();
        for (String parameter : body.split("&")) {
            String[] pair = parameter.split("=", 2);
            form.put(pair[0], URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
        }
        return form;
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
