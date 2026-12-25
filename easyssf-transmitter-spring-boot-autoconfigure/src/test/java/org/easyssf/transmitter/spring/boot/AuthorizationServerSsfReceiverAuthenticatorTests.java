package org.easyssf.transmitter.spring.boot;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.easyssf.test.TestTlsIdentity;
import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.spring.boot.authorizationserver.AuthorizationServerSsfReceiverAuthenticator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Receivers that are the clients of an authorization server which keeps the tokens it
 * issued. The tokens that are JWTs without such a service are covered by the test of the
 * example authorization server.
 */
class AuthorizationServerSsfReceiverAuthenticatorTests {

    private static final String ISSUER = "https://idp.example";

    private static final URI STREAMS = URI.create(ISSUER + "/streams?stream_id=1");

    private static X509Certificate certificate;

    private static X509Certificate otherCertificate;

    private final RegisteredClient client = RegisteredClient.withId("id-1")
        .clientId("receiver-client")
        .clientSecret("{noop}secret")
        .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
        .redirectUri("https://receiver.example/callback")
        .scope("ssf.manage")
        .scope("ssf.read")
        .scope("profile")
        .build();

    private final OAuth2AuthorizationService authorizations = new InMemoryOAuth2AuthorizationService();

    private final AuthorizationServerSsfReceiverAuthenticator authenticator = new AuthorizationServerSsfReceiverAuthenticator(
            new InMemoryRegisteredClientRepository(this.client), this.authorizations, null);

    @BeforeAll
    static void certificates(@TempDir Path directory) {
        certificate = TestTlsIdentity.create(directory, "receiver").certificate();
        otherCertificate = TestTlsIdentity.create(directory, "somebody-else").certificate();
    }

    // ---- bearer tokens

    @Test
    void tokenTheAuthorizationServerDidNotIssueIsRefused() {
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer unknown").refused()).isTrue();
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer ").refused()).isTrue();
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer").refused()).isTrue();
        assertThat(this.authenticator.authenticate(ISSUER, "Basic cmVjZWl2ZXI6c2VjcmV0").refused()).isTrue();
    }

    @Test
    void expiredAndRevokedTokensAreRefused() {
        issue("expired-token", Instant.now().minusSeconds(5), false, null, "ssf.manage");
        issue("revoked-token", Instant.now().plusSeconds(60), true, null, "ssf.manage");
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer expired-token").refused()).isTrue();
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer revoked-token").refused()).isTrue();
    }

    @Test
    void tokenAUserGotForTheClientIsRefusedUnlessThatIsAllowed() {
        issue("user-token", AuthorizationGrantType.AUTHORIZATION_CODE, "alice", null, "ssf.manage");
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer user-token").refused()).isTrue();

        this.authenticator.setClientCredentialsOnly(false);
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer user-token").receiver())
            .isEqualTo("receiver-client");
    }

    @Test
    void requestWithoutCredentialsIsChallenged() {
        SsfReceiverAuthenticator.Result result = this.authenticator.authenticate(ISSUER, null);
        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.refused()).isFalse();
    }

    @Test
    void tokenWithoutAScopeOfSsfIsTheClientWithoutAccess() {
        issue("profile-token", null, "profile");
        SsfReceiverAuthenticator.Result result = this.authenticator.authenticate(ISSUER, "Bearer profile-token");
        // known, so 403 and not 401
        assertThat(result.receiver()).isEqualTo("receiver-client");
        assertThat(result.access()).isEqualTo(SsfReceiverAccess.NONE);
    }

    @Test
    void scopesDecideWhatTheClientMayDo() {
        issue("read-token", null, "ssf.read", "profile");
        issue("manage-token", null, "ssf.manage");
        issue("both-token", null, "ssf.read", "ssf.manage");
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer read-token").access())
            .isEqualTo(SsfReceiverAccess.READ);
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer manage-token").access())
            .isEqualTo(SsfReceiverAccess.MANAGE);
        assertThat(this.authenticator.authenticate(ISSUER, "bearer both-token").access())
            .isEqualTo(SsfReceiverAccess.MANAGE);
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer manage-token").receiver())
            .isEqualTo("receiver-client");

        this.authenticator.setManageScope("streams.admin");
        this.authenticator.setReadScope("streams.view");
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer manage-token").access())
            .isEqualTo(SsfReceiverAccess.NONE);
    }

    @Test
    void clientThatIsNoConfiguredReceiverHasNoAccessWhereOnlyThoseAreReceivers() {
        issue("manage-token", null, "ssf.manage");
        this.authenticator.setConfiguredClientsOnly(true);
        SsfReceiverAuthenticator.Result result = this.authenticator.authenticate(ISSUER, "Bearer manage-token");
        assertThat(result.access()).isEqualTo(SsfReceiverAccess.NONE);

        register("acme", ISSUER, SsfReceiverAccess.MANAGE);
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer manage-token").access())
            .isEqualTo(SsfReceiverAccess.MANAGE);
    }

    @Test
    void configuredReceiverHasItsNameAndNoMoreAccessThanItIsGiven() {
        issue("manage-token", null, "ssf.manage");
        issue("read-token", null, "ssf.read");
        issue("profile-token", null, "profile");
        register("acme", ISSUER, SsfReceiverAccess.READ);
        SsfReceiverAuthenticator.Result result = this.authenticator.authenticate(ISSUER, "Bearer manage-token");
        assertThat(result.receiver()).isEqualTo("acme");
        // the token would allow more than the receiver is given
        assertThat(result.access()).isEqualTo(SsfReceiverAccess.READ);
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer read-token").access())
            .isEqualTo(SsfReceiverAccess.READ);
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer profile-token").access())
            .isEqualTo(SsfReceiverAccess.NONE);
        // at another transmitter the client is not registered, and a receiver of its own
        // name
        SsfReceiverAuthenticator.Result elsewhere = this.authenticator.authenticate("https://other.example",
                "Bearer manage-token");
        assertThat(elsewhere.receiver()).isEqualTo("receiver-client");
        assertThat(elsewhere.access()).isEqualTo(SsfReceiverAccess.MANAGE);
    }

    private void register(String name, String issuer, SsfReceiverAccess access) {
        SsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(issuer,
                SsfReceiverRegistration.builder(name).clientId("receiver-client").access(access).build());
        this.authenticator.setReceiverRegistrations(registrations);
    }

    // ---- tokens bound to a client certificate, RFC 8705

    @Test
    void tokenBoundToACertificateIsRefusedWithoutThatCertificate() throws Exception {
        issue("mtls-token", Map.of("x5t#S256", thumbprint(certificate)), "ssf.manage");
        assertThat(authenticate("GET", "Bearer mtls-token", null, null).refused()).isTrue();
        assertThat(authenticate("GET", "Bearer mtls-token", null, otherCertificate).refused()).isTrue();
        // a certificate does not make a token of another kind good
        assertThat(authenticate("GET", "Bearer unknown", null, certificate).refused()).isTrue();
    }

    @Test
    void tokenBoundToACertificateIsAcceptedFromItsHolder() throws Exception {
        issue("mtls-token", Map.of("x5t#S256", thumbprint(certificate)), "ssf.manage");
        assertThat(authenticate("GET", "Bearer mtls-token", null, certificate).receiver()).isEqualTo("receiver-client");
        // and a bearer token stays one, with or without a certificate
        issue("bearer-token", null, "ssf.manage");
        assertThat(authenticate("GET", "Bearer bearer-token", null, certificate).isAuthenticated()).isTrue();
    }

    // ---- tokens bound to a key, DPoP, RFC 9449

    @Test
    void tokenBoundToAKeyIsRefusedWithoutAProofForThisRequest() throws Exception {
        ECKey key = new ECKeyGenerator(Curve.P_256).generate();
        ECKey otherKey = new ECKeyGenerator(Curve.P_256).generate();
        issue("dpop-token", Map.of("jkt", key.computeThumbprint().toString()), "ssf.manage");
        String target = ISSUER + "/streams";

        // as a bearer token, RFC 9449, section 7.1
        assertThat(authenticate("GET", "Bearer dpop-token", proof(key, "GET", target, "dpop-token"), null).refused())
            .isTrue();
        assertThat(authenticate("GET", "DPoP dpop-token", null, null).refused()).isTrue();
        assertThat(authenticate("GET", "DPoP dpop-token", "not-a-proof", null).refused()).isTrue();
        // a proof of another key, for another method, another URL or another token
        assertThat(authenticate("GET", "DPoP dpop-token", proof(otherKey, "GET", target, "dpop-token"), null).refused())
            .isTrue();
        assertThat(authenticate("GET", "DPoP dpop-token", proof(key, "POST", target, "dpop-token"), null).refused())
            .isTrue();
        assertThat(authenticate("GET", "DPoP dpop-token", proof(key, "GET", ISSUER + "/status", "dpop-token"), null)
            .refused()).isTrue();
        assertThat(authenticate("GET", "DPoP dpop-token", proof(key, "GET", target, "another-token"), null).refused())
            .isTrue();
        // a proof that was used before
        String proof = proof(key, "GET", target, "dpop-token");
        assertThat(authenticate("GET", "DPoP dpop-token", proof, null).isAuthenticated()).isTrue();
        assertThat(authenticate("GET", "DPoP dpop-token", proof, null).refused()).isTrue();
    }

    @Test
    void schemeAndBindingHaveToFit() throws Exception {
        ECKey key = new ECKeyGenerator(Curve.P_256).generate();
        issue("bearer-token", null, "ssf.manage");
        issue("odd-token", Map.of("kid", "some-key"), "ssf.manage");
        issue("empty-token", Map.of(), "ssf.manage");
        // the DPoP scheme is for tokens that are bound to a key
        assertThat(
                authenticate("GET", "DPoP bearer-token", proof(key, "GET", ISSUER + "/streams", "bearer-token"), null)
                    .refused())
            .isTrue();
        // bound in a way that is not known here: refused, not taken for a bearer token
        assertThat(authenticate("GET", "Bearer odd-token", null, certificate).refused()).isTrue();
        assertThat(authenticate("GET", "Bearer empty-token", null, null).refused()).isTrue();
    }

    @Test
    void tokenBoundToAKeyIsAcceptedWithAProofOfItsHolder() throws Exception {
        ECKey key = new ECKeyGenerator(Curve.P_256).generate();
        issue("dpop-token", Map.of("jkt", key.computeThumbprint().toString()), "ssf.read");
        SsfReceiverAuthenticator.Result result = authenticate("GET", "DPoP dpop-token",
                proof(key, "GET", ISSUER + "/streams", "dpop-token"), null);
        assertThat(result.receiver()).isEqualTo("receiver-client");
        assertThat(result.access()).isEqualTo(SsfReceiverAccess.READ);
    }

    private SsfReceiverAuthenticator.Result authenticate(String method, String authorization, String proof,
            X509Certificate clientCertificate) {
        Map<String, String> headers = new HashMap<>();
        headers.put("authorization", authorization);
        if (proof != null) {
            headers.put("DPoP", proof);
        }
        return this.authenticator.authenticate(SsfAuthenticationRequest.builder(ISSUER)
            .method(method)
            .uri(STREAMS)
            .headers(headers)
            .clientCertificate(clientCertificate)
            .build());
    }

    /**
     * A DPoP proof, RFC 9449, section 4.2.
     */
    private static String proof(ECKey key, String method, String url, String accessToken) throws Exception {
        SignedJWT proof = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("dpop+jwt"))
                    .jwk(key.toPublicJWK())
                    .build(),
                new JWTClaimsSet.Builder().claim("htm", method)
                    .claim("htu", url)
                    .issueTime(new Date())
                    .jwtID(UUID.randomUUID().toString())
                    .claim("ath", sha256(accessToken.getBytes(StandardCharsets.US_ASCII)))
                    .build());
        proof.sign(new ECDSASigner(key));
        return proof.serialize();
    }

    private static String thumbprint(X509Certificate certificate) throws Exception {
        return sha256(certificate.getEncoded());
    }

    private static String sha256(byte[] value) throws Exception {
        return Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(value));
    }

    private void issue(String value, Map<String, Object> confirmation, String... scopes) {
        issue(value, Instant.now().plusSeconds(60), false, confirmation, scopes);
    }

    private void issue(String value, Instant expiresAt, boolean revoked, Map<String, Object> confirmation,
            String... scopes) {
        save(value, AuthorizationGrantType.CLIENT_CREDENTIALS, this.client.getClientId(), expiresAt, revoked,
                confirmation, scopes);
    }

    private void issue(String value, AuthorizationGrantType grantType, String principal,
            Map<String, Object> confirmation, String... scopes) {
        save(value, grantType, principal, Instant.now().plusSeconds(60), false, confirmation, scopes);
    }

    private void save(String value, AuthorizationGrantType grantType, String principal, Instant expiresAt,
            boolean revoked, Map<String, Object> confirmation, String... scopes) {
        OAuth2AccessToken token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, value,
                expiresAt.minusSeconds(120), expiresAt, Set.of(scopes));
        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", principal);
        if (confirmation != null) {
            claims.put("cnf", confirmation);
        }
        this.authorizations.save(OAuth2Authorization.withRegisteredClient(this.client)
            .id("authorization-" + value)
            .principalName(principal)
            .authorizationGrantType(grantType)
            .token(token, (metadata) -> {
                metadata.put(OAuth2Authorization.Token.INVALIDATED_METADATA_NAME, revoked);
                metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claims);
            })
            .build());
    }

}
