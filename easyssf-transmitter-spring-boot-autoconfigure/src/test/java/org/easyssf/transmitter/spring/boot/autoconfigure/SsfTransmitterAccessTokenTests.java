package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.transmitter.auth.oauth2.SsfAccessTokenVerifier;
import org.easyssf.transmitter.auth.oauth2.SsfOAuth2Settings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The access tokens the starter takes with the JwtDecoder of Spring Security: the ones
 * the verifier of the library takes.
 */
class SsfTransmitterAccessTokenTests {

    private static HttpServer authorizationServer;

    private static String issuer;

    private static RSAKey rsaKey;

    private static ECKey ecKey;

    @BeforeAll
    static void startAuthorizationServer() throws Exception {
        rsaKey = new RSAKeyGenerator(2048).keyID("rsa").generate();
        ecKey = new ECKeyGenerator(Curve.P_256).keyID("ec").generate();
        byte[] keys = new JWKSet(java.util.List.<JWK>of(rsaKey.toPublicJWK(), ecKey.toPublicJWK())).toString()
            .getBytes(StandardCharsets.UTF_8);
        authorizationServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        authorizationServer.createContext("/keys", (exchange) -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, keys.length);
            exchange.getResponseBody().write(keys);
            exchange.close();
        });
        authorizationServer.start();
        issuer = "http://127.0.0.1:" + authorizationServer.getAddress().getPort();
    }

    @AfterAll
    static void stopAuthorizationServer() {
        authorizationServer.stop(0);
    }

    private static String token(JWSAlgorithm algorithm, JWSSigner signer, String keyId, JOSEObjectType type,
            String tokenIssuer) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(algorithm).type(type).keyID(keyId).build(),
                new JWTClaimsSet.Builder().issuer(tokenIssuer)
                    .subject("ssf-client")
                    .claim("client_id", "ssf-client")
                    .issueTime(new Date())
                    .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                    .build());
        jwt.sign(signer);
        return jwt.serialize();
    }

    /**
     * RFC 9068, section 2.1 names the type at+jwt; authorization servers that are older
     * say JWT or nothing. Spring Security takes the last two by itself.
     */
    @Test
    void accessTokenOfTheTypeOfRfc9068IsTakenAsOneThatSaysJwtOrNothing() throws Exception {
        SsfAccessTokenVerifier verifier = SsfTransmitterOAuth2AutoConfiguration.verifier(issuer, issuer + "/keys",
                new JdkSsfHttpClient(), SsfOAuth2Settings.DEFAULTS);
        RSASSASigner rsa = new RSASSASigner(rsaKey);
        assertThat(verifier.verify(token(JWSAlgorithm.RS256, rsa, "rsa", new JOSEObjectType("at+jwt"), issuer)))
            .containsEntry("client_id", "ssf-client");
        assertThat(verifier.verify(token(JWSAlgorithm.RS256, rsa, "rsa", JOSEObjectType.JWT, issuer))).isNotNull();
        assertThat(verifier.verify(token(JWSAlgorithm.RS256, rsa, "rsa", null, issuer))).isNotNull();
        // RFC 9068, section 4 has the type with its media type written out as well
        assertThat(verifier
            .verify(token(JWSAlgorithm.RS256, rsa, "rsa", new JOSEObjectType("application/at+jwt"), issuer)))
            .isNotNull();
        // an EC signature as well
        assertThat(verifier
            .verify(token(JWSAlgorithm.ES256, new ECDSASigner(ecKey), "ec", new JOSEObjectType("at+jwt"), issuer)))
            .isNotNull();

        // no access token by its type: a SET, an ID token of another kind
        assertThat(verifier.verify(token(JWSAlgorithm.RS256, rsa, "rsa", new JOSEObjectType("secevent+jwt"), issuer)))
            .isNull();
        // one that has expired
        SignedJWT expired = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).type(new JOSEObjectType("at+jwt")).keyID("rsa").build(),
                new JWTClaimsSet.Builder().issuer(issuer)
                    .expirationTime(Date.from(Instant.now().minusSeconds(600)))
                    .build());
        expired.sign(rsa);
        assertThat(verifier.verify(expired.serialize())).isNull();
        // one that does not say when it expires (RFC 9068, section 2.2)
        SignedJWT forever = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).type(new JOSEObjectType("at+jwt")).keyID("rsa").build(),
                new JWTClaimsSet.Builder().issuer(issuer).issueTime(new Date()).build());
        forever.sign(rsa);
        assertThat(verifier.verify(forever.serialize())).isNull();
        // and of another issuer
        assertThat(verifier
            .verify(token(JWSAlgorithm.RS256, rsa, "rsa", new JOSEObjectType("at+jwt"), "https://other.example")))
            .isNull();
    }

}
