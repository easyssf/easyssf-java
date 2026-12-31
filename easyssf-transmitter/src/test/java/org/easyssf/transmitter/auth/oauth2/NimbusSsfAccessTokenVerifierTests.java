package org.easyssf.transmitter.auth.oauth2;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpResponse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * The verification of access tokens that are JWTs for an application that has none of its
 * own: which tokens are refused, and where the keys of the issuer come from.
 */
class NimbusSsfAccessTokenVerifierTests {

    private static final String ISSUER = "https://login.acme.example/realms/main";

    private static final URI JWKS = URI.create("https://login.acme.example/realms/main/keys");

    private static RSAKey key;

    private static RSAKey otherKey;

    /** what the authorization server answers, by URL */
    private final Map<String, SsfHttpResponse> answers = new LinkedHashMap<>();

    private final List<String> asked = new ArrayList<>();

    private final SsfHttpClient httpClient = (request) -> {
        this.asked.add(request.uri().toString());
        return this.answers.getOrDefault(request.uri().toString(), new SsfHttpResponse(404, Map.of(), ""));
    };

    NimbusSsfAccessTokenVerifierTests() {
        this.answers.put(JWKS.toString(), json(new JWKSet(key.toPublicJWK()).toString()));
    }

    @BeforeAll
    static void keys() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("key-1").generate();
        otherKey = new RSAKeyGenerator(2048).keyID("key-1").generate();
    }

    private static SsfHttpResponse json(String body) {
        return new SsfHttpResponse(200, Map.of("Content-Type", List.of("application/json")), body);
    }

    private NimbusSsfAccessTokenVerifier verifier() {
        return new NimbusSsfAccessTokenVerifier(ISSUER, JWKS, this.httpClient);
    }

    @Test
    void tokenThatIsNotSignedWithAKeyOfTheIssuerIsRefused() throws Exception {
        assertThat(verifier().verify(token(otherKey, (claims) -> {
        }))).isNull();
        assertThat(verifier().verify("not-a-jwt")).isNull();
        assertThat(verifier().verify("")).isNull();
    }

    @Test
    void tokenWithoutASignatureOrWithASymmetricOneIsRefused() throws Exception {
        JWTClaimsSet claims = claims().build();
        assertThat(verifier().verify(new PlainJWT(claims).serialize())).isNull();
        // signed with the public key as a secret, the confusion of algorithms
        SignedJWT symmetric = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).keyID("key-1").build(), claims);
        symmetric.sign(new MACSigner(key.toRSAPublicKey().getEncoded()));
        assertThat(verifier().verify(symmetric.serialize())).isNull();
    }

    @Test
    void tokenOfAnotherIssuerIsRefused() throws Exception {
        assertThat(verifier().verify(token(key, (claims) -> claims.issuer("https://login.evil.example")))).isNull();
        assertThat(verifier().verify(token(key, (claims) -> claims.issuer(null)))).isNull();
    }

    @Test
    void tokenThatHasExpiredOrNeverDoesIsRefused() throws Exception {
        assertThat(verifier()
            .verify(token(key, (claims) -> claims.expirationTime(Date.from(Instant.now().minusSeconds(600))))))
            .isNull();
        assertThat(verifier().verify(token(key, (claims) -> claims.expirationTime(null)))).isNull();
        assertThat(verifier()
            .verify(token(key, (claims) -> claims.notBeforeTime(Date.from(Instant.now().plusSeconds(600)))))).isNull();
    }

    @Test
    void jwtThatIsNoAccessTokenByItsTypeIsRefused() throws Exception {
        // RFC 9068, section 4: a JWT of another kind, a DPoP proof or a SET, is no token
        assertThat(verifier().verify(token(key, new JOSEObjectType("dpop+jwt"), (claims) -> {
        }))).isNull();
        assertThat(verifier().verify(token(key, new JOSEObjectType("secevent+jwt"), (claims) -> {
        }))).isNull();
    }

    @Test
    void keysThatCannotBeReadAreNotTheFaultOfTheToken() throws Exception {
        this.answers.put(JWKS.toString(), new SsfHttpResponse(503, Map.of(), ""));
        NimbusSsfAccessTokenVerifier verifier = verifier();
        String token = token(key, (claims) -> {
        });
        assertThatIllegalStateException().isThrownBy(() -> verifier.verify(token));
    }

    /**
     * A token that names a key nobody knows has the keys read again, which Nimbus does
     * once in a while only. Such tokens are what anybody can send: they are bad tokens,
     * and the receivers of the issuer are known all the same.
     */
    @Test
    void tokensWithKeysNobodyKnowsDoNotKeepTheReceiversOfTheirIssuerOut() throws Exception {
        NimbusSsfAccessTokenVerifier verifier = verifier();
        IssuerSsfReceiverAuthenticator authenticator = new IssuerSsfReceiverAuthenticator(
                Map.of(new IssuerSsfReceiverAuthenticator.Client(ISSUER, "ssf-client"), "acme"), (issuer) -> verifier);
        for (int tokens = 0; tokens < 3; tokens++) {
            RSAKey unknown = new RSAKeyGenerator(2048).keyID("unknown-" + tokens).generate();
            String token = token(unknown, (claims) -> {
            });
            assertThat(verifier.verify(token)).as("token " + tokens).isNull();
            assertThat(authenticator.authenticate("https://transmitter.example", "Bearer " + token).isAuthenticated())
                .isFalse();
        }
        assertThat(authenticator.authenticate("https://transmitter.example", "Bearer " + token(key, (claims) -> {
        })).receiver()).isEqualTo("acme");
        // and the keys were not read for every one of them
        assertThat(this.asked).hasSizeLessThan(4);
    }

    @Test
    void keysAreReadFromHttpsOrFromThisMachineOnly() {
        assertThatIllegalArgumentException().isThrownBy(() -> new NimbusSsfAccessTokenVerifier(ISSUER,
                URI.create("http://login.acme.example/keys"), this.httpClient));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> NimbusSsfAccessTokenVerifier.ofIssuer("http://login.acme.example", this.httpClient));
        // and from where it is allowed for development
        SsfOAuth2Settings development = SsfOAuth2Settings.builder()
            .insecureUrlPatterns(List.of("http://keycloak:8080/*"))
            .build();
        assertThat(new NimbusSsfAccessTokenVerifier("http://keycloak:8080/realms/main",
                URI.create("http://keycloak:8080/realms/main/keys"), this.httpClient, development))
            .isNotNull();
        assertThatIllegalArgumentException().isThrownBy(() -> new NimbusSsfAccessTokenVerifier(ISSUER,
                URI.create("http://login.acme.example/keys"), this.httpClient, development));
        assertThatIllegalStateException()
            .isThrownBy(() -> SsfAccessTokenVerifierFactory.nimbus(this.httpClient, development)
                .create("http://keycloak:8080/realms/main", null))
            .withMessageContaining("could not be read");
        assertThat(new NimbusSsfAccessTokenVerifier("http://localhost:8080/realms/main",
                URI.create("http://localhost:8080/realms/main/keys"), this.httpClient))
            .isNotNull();
    }

    /**
     * RFC 8414, section 3 puts the metadata at the root of the host, which is another URL
     * than the issuer: what allows the issuer for development does not allow it by that.
     */
    @Test
    void metadataIsReadFromUrlsThatAreAllowedOnly() {
        String issuer = "http://keycloak:8080/realms/main";
        SsfOAuth2Settings realms = SsfOAuth2Settings.builder()
            .insecureUrlPatterns(List.of("http://keycloak:8080/realms/*"))
            .build();
        assertThatIllegalStateException()
            .isThrownBy(() -> SsfAuthorizationServerMetadata.jwkSetUri(issuer, this.httpClient, realms))
            .withMessageContaining("could not be read");
        assertThat(this.asked).containsExactly(issuer + "/.well-known/openid-configuration");

        // nor are the keys read from wherever the metadata says
        this.answers.put(issuer + "/.well-known/openid-configuration",
                json(JSONObjectUtils.toJSONString(Map.of("issuer", issuer, "jwks_uri", "http://keycloak:8080/keys"))));
        assertThatIllegalStateException()
            .isThrownBy(() -> SsfAuthorizationServerMetadata.jwkSetUri(issuer, this.httpClient, realms))
            .withMessageContaining("jwks_uri");
        this.answers.put(issuer + "/.well-known/openid-configuration",
                json(JSONObjectUtils.toJSONString(Map.of("issuer", issuer, "jwks_uri", issuer + "/keys"))));
        assertThat(SsfAuthorizationServerMetadata.jwkSetUri(issuer, this.httpClient, realms))
            .hasToString(issuer + "/keys");

        // an issuer without a path does not fit a pattern its metadata fits: it is the
        // metadata that is called
        SsfOAuth2Settings host = SsfOAuth2Settings.builder()
            .insecureUrlPatterns(List.of("http://keycloak:8080/*"))
            .build();
        this.answers.put("http://keycloak:8080/.well-known/openid-configuration", json(JSONObjectUtils
            .toJSONString(Map.of("issuer", "http://keycloak:8080", "jwks_uri", "http://keycloak:8080/keys"))));
        assertThat(NimbusSsfAccessTokenVerifier.ofIssuer("http://keycloak:8080", this.httpClient, host)).isNotNull();
        assertThat(SsfAuthorizationServerMetadata.mayBeRead("http://keycloak:8080", host)).isTrue();
        assertThat(SsfAuthorizationServerMetadata.mayBeRead("http://other:8080", host)).isFalse();
        assertThat(SsfAuthorizationServerMetadata.mayBeRead("not a url", host)).isFalse();
    }

    @Test
    void goodTokenIsVerifiedAndItsClaimsAreReturned() throws Exception {
        NimbusSsfAccessTokenVerifier verifier = verifier();
        Map<String, Object> claims = verifier.verify(token(key, (changed) -> {
        }));
        assertThat(claims).containsEntry("iss", ISSUER)
            .containsEntry("client_id", "ssf-client")
            .containsEntry("scope", "ssf.manage")
            .containsKeys("aud", "exp");
        // RFC 9068 names at+jwt; authorization servers that are older say JWT or nothing
        assertThat(verifier.verify(token(key, JOSEObjectType.JWT, (changed) -> {
        }))).isNotNull();
        assertThat(verifier.verify(token(key, null, (changed) -> {
        }))).isNotNull();
        // RFC 9068, section 4 has the type with its media type written out as well
        assertThat(verifier.verify(token(key, new JOSEObjectType("application/at+jwt"), (changed) -> {
        }))).isNotNull();
        // the keys are kept
        assertThat(this.asked).containsExactly(JWKS.toString());
    }

    @Test
    void keysAreFoundThroughTheMetadataOfTheIssuer() throws Exception {
        String oidc = ISSUER + "/.well-known/openid-configuration";
        String oauth = "https://login.acme.example/.well-known/oauth-authorization-server/realms/main";
        // RFC 8414, section 3.3: the metadata has to be of the issuer that was asked for
        this.answers.put(oidc, json(JSONObjectUtils
            .toJSONString(Map.of("issuer", "https://login.evil.example", "jwks_uri", JWKS.toString()))));
        assertThatIllegalStateException()
            .isThrownBy(() -> NimbusSsfAccessTokenVerifier.ofIssuer(ISSUER, this.httpClient))
            // what the other side says it is is not quoted
            .withMessageContaining("is of another issuer")
            .withMessageNotContaining("login.evil.example");
        this.answers.put(oidc, json(JSONObjectUtils.toJSONString(Map.of("issuer", ISSUER))));
        assertThatIllegalStateException()
            .isThrownBy(() -> NimbusSsfAccessTokenVerifier.ofIssuer(ISSUER, this.httpClient))
            .withMessageContaining("jwks_uri");
        this.answers.put(oidc, json(
                JSONObjectUtils.toJSONString(Map.of("issuer", ISSUER, "jwks_uri", "http://login.acme.example/keys"))));
        assertThatIllegalStateException()
            .isThrownBy(() -> NimbusSsfAccessTokenVerifier.ofIssuer(ISSUER, this.httpClient))
            .withMessageContaining("https");
        this.answers.remove(oidc);
        assertThatIllegalStateException()
            .isThrownBy(() -> NimbusSsfAccessTokenVerifier.ofIssuer(ISSUER, this.httpClient))
            .withMessageContaining("could not be read");

        // OpenID Connect Discovery 1.0, section 4
        this.answers.put(oidc,
                json(JSONObjectUtils.toJSONString(Map.of("issuer", ISSUER, "jwks_uri", JWKS.toString()))));
        String token = token(key, (claims) -> {
        });
        assertThat(NimbusSsfAccessTokenVerifier.ofIssuer(ISSUER, this.httpClient).verify(token)).isNotNull();
        // what an integration asks for, with a JWK Set URI or without
        SsfAccessTokenVerifierFactory factory = SsfAccessTokenVerifierFactory.nimbus(this.httpClient);
        assertThat(factory.create(ISSUER, null).verify(token)).isNotNull();
        assertThat(factory.create(ISSUER, " ").verify(token)).isNotNull();
        this.answers.remove(oidc);
        assertThat(factory.create(ISSUER, JWKS.toString()).verify(token)).isNotNull();
        this.answers.put(oidc,
                json(JSONObjectUtils.toJSONString(Map.of("issuer", ISSUER, "jwks_uri", JWKS.toString()))));
        // and RFC 8414, section 3, where there is no such document
        this.answers.put(oauth, this.answers.remove(oidc));
        assertThat(NimbusSsfAccessTokenVerifier.ofIssuer(ISSUER, this.httpClient).verify(token)).isNotNull();
        // or the OpenID document where RFC 8414, section 5 has an issuer with a path
        // put it
        this.answers.put("https://login.acme.example/.well-known/openid-configuration/realms/main",
                this.answers.remove(oauth));
        assertThat(NimbusSsfAccessTokenVerifier.ofIssuer(ISSUER, this.httpClient).verify(token)).isNotNull();
    }

    private static JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().issuer(ISSUER)
            .subject("ssf-client")
            .audience("https://transmitter.example")
            .claim("client_id", "ssf-client")
            .claim("scope", "ssf.manage")
            .issueTime(new Date())
            .expirationTime(Date.from(Instant.now().plusSeconds(300)));
    }

    private static String token(RSAKey signingKey, Consumer<JWTClaimsSet.Builder> change) throws Exception {
        return token(signingKey, new JOSEObjectType("at+jwt"), change);
    }

    private static String token(RSAKey signingKey, JOSEObjectType type, Consumer<JWTClaimsSet.Builder> change)
            throws Exception {
        JWTClaimsSet.Builder claims = claims();
        change.accept(claims);
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).type(type).keyID(signingKey.getKeyID()).build(),
                claims.build());
        jwt.sign(new RSASSASigner(signingKey));
        return jwt.serialize();
    }

    @Test
    void uncheckedJwksTransportFailureKeepsTheEndpointOutOfTheMessage() throws Exception {
        URI endpoint = URI.create(JWKS + "?key=transmitter-secret");
        NimbusSsfAccessTokenVerifier verifier = new NimbusSsfAccessTokenVerifier(ISSUER, endpoint, (request) -> {
            throw new IllegalStateException("GET failed for " + request.uri());
        });
        String token = token(key, (claims) -> {
        });
        assertThatIllegalStateException().isThrownBy(() -> verifier.verify(token))
            .withMessageNotContaining("transmitter-secret");
    }

}
