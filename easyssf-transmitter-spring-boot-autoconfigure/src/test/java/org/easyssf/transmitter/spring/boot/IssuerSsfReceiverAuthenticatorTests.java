package org.easyssf.transmitter.spring.boot;

import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.spring.boot.oauth2.IssuerSsfReceiverAuthenticator;
import org.easyssf.transmitter.spring.boot.oauth2.IssuerSsfReceiverAuthenticator.Client;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Receivers that are clients of other authorization servers, here two of them, each with
 * a key of its own and a client that is called the same.
 */
class IssuerSsfReceiverAuthenticatorTests {

    private static final String TRANSMITTER = "https://transmitter.example";

    private static final String ACME = "https://login.acme.example";

    private static final String GLOBEX = "https://login.globex.example/realms/main";

    private static RSAKey acmeKey;

    private static RSAKey globexKey;

    private final SsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();

    private final IssuerSsfReceiverAuthenticator authenticator = new IssuerSsfReceiverAuthenticator(
            Map.of(new Client(ACME, "ssf-client"), "acme", new Client(GLOBEX, "ssf-client"), "globex"),
            IssuerSsfReceiverAuthenticatorTests::decoder);

    IssuerSsfReceiverAuthenticatorTests() {
        this.authenticator.setReceiverRegistrations(this.registrations);
    }

    @BeforeAll
    static void keys() throws Exception {
        acmeKey = new RSAKeyGenerator(2048).keyID("acme").generate();
        globexKey = new RSAKeyGenerator(2048).keyID("globex").generate();
    }

    private static JwtDecoder decoder(String issuer) {
        try {
            RSAPublicKey key = (ACME.equals(issuer) ? acmeKey : globexKey).toRSAPublicKey();
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key).build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
            return decoder;
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void tokenOfAnIssuerNoReceiverHasIsRefused() throws Exception {
        assertRefused(token(acmeKey, "https://login.evil.example", (claims) -> {
        }));
        assertRefused("not-a-jwt");
        assertRefused("");
    }

    @Test
    void tokenThatIsNotSignedByItsIssuerIsRefused() throws Exception {
        // the issuer of acme, the key of globex
        assertRefused(token(globexKey, ACME, (claims) -> {
        }));
    }

    @Test
    void expiredTokenIsRefused() throws Exception {
        assertRefused(
                token(acmeKey, ACME, (claims) -> claims.expirationTime(Date.from(Instant.now().minusSeconds(600)))));
    }

    @Test
    void tokenThatIsNotForTheTransmitterIsRefused() throws Exception {
        assertRefused(token(acmeKey, ACME, (claims) -> claims.audience("https://api.acme.example")));
        assertRefused(token(acmeKey, ACME, (claims) -> claims.audience((String) null)));
        // unless that audience is one the transmitter is known by
        this.authenticator.setAudiences(List.of("https://api.acme.example"));
        assertThat(authenticate(token(acmeKey, ACME, (claims) -> claims.audience("https://api.acme.example")))
            .isAuthenticated()).isTrue();
    }

    @Test
    void tokenOfAClientThatIsNoReceiverIsRefused() throws Exception {
        assertRefused(token(acmeKey, ACME,
                (claims) -> claims.claim("client_id", "another-client").subject("another-client")));
        assertRefused(token(acmeKey, ACME, (claims) -> claims.claim("client_id", null)));
    }

    @Test
    void tokenAUserGotForTheClientIsRefusedUnlessThatIsAllowed() throws Exception {
        String ofAlice = token(acmeKey, ACME, (claims) -> claims.subject("alice"));
        assertRefused(ofAlice);
        this.authenticator.setClientCredentialsOnly(false);
        assertThat(authenticate(ofAlice).receiver()).isEqualTo("acme");
    }

    @Test
    void sameClientIdentifierAtTwoIssuersIsTwoReceivers() throws Exception {
        assertThat(authenticate(token(acmeKey, ACME, (claims) -> {
        })).receiver()).isEqualTo("acme");
        assertThat(authenticate(token(globexKey, GLOBEX, (claims) -> {
        })).receiver()).isEqualTo("globex");
    }

    @Test
    void tokenThatShowsInAnotherWayWhoseItIsIsRefusedUnlessThatWayIsSet() throws Exception {
        // Keycloak: the service account of the client as the user
        String keycloak = token(globexKey, GLOBEX, (claims) -> claims.subject("6f1c0d5e-service-account")
            .claim("preferred_username", "service-account-ssf-client"));
        String other = token(acmeKey, ACME,
                (claims) -> claims.subject("ssf-client@clients").claim("gty", "client-credentials"));
        assertRefused(keycloak);
        assertRefused(other);
        this.authenticator.setClientTokenClaims(
                Map.of("preferred_username", "service-account-{client_id:lowercase}", "gty", "client-credentials"));
        assertThat(authenticate(keycloak).receiver()).isEqualTo("globex");
        assertThat(authenticate(other).receiver()).isEqualTo("acme");
        // a user who is called like the client is not the client
        assertRefused(
                token(acmeKey, ACME, (claims) -> claims.subject("alice").claim("preferred_username", "ssf-client")));
        // and what is set takes the place of the default
        assertRefused(token(acmeKey, ACME, (claims) -> {
        }));
    }

    @Test
    void clientIsReadFromTheClaimsAuthorizationServersUse() throws Exception {
        // Keycloak: azp
        String keycloak = token(globexKey, GLOBEX,
                (claims) -> claims.claim("client_id", null).claim("azp", "ssf-client"));
        assertThat(authenticate(keycloak).receiver()).isEqualTo("globex");
        // the scopes as an array in scp
        String other = token(acmeKey, ACME, (claims) -> claims.claim("scope", null).claim("scp", List.of("ssf.read")));
        assertThat(authenticate(other).access()).isEqualTo(SsfReceiverAccess.READ);
        // a claim of its own
        this.authenticator.setClientIdClaims(List.of("cid"));
        assertRefused(keycloak);
        assertThat(authenticate(token(acmeKey, ACME, (claims) -> claims.claim("cid", "ssf-client"))).receiver())
            .isEqualTo("acme");
    }

    @Test
    void scopesAndRegistrationDecideWhatTheReceiverMayDo() throws Exception {
        assertThat(authenticate(token(acmeKey, ACME, (claims) -> {
        })).access()).isEqualTo(SsfReceiverAccess.MANAGE);
        assertThat(authenticate(token(acmeKey, ACME, (claims) -> claims.claim("scope", "openid ssf.read"))).access())
            .isEqualTo(SsfReceiverAccess.READ);
        // a good token that is not for stream management: known, without access
        SsfReceiverAuthenticator.Result other = authenticate(
                token(acmeKey, ACME, (claims) -> claims.claim("scope", "profile")));
        assertThat(other.receiver()).isEqualTo("acme");
        assertThat(other.access()).isEqualTo(SsfReceiverAccess.NONE);

        this.registrations.save(TRANSMITTER,
                SsfReceiverRegistration.builder("acme").access(SsfReceiverAccess.READ).build());
        assertThat(authenticate(token(acmeKey, ACME, (claims) -> {
        })).access()).isEqualTo(SsfReceiverAccess.READ);
    }

    private void assertRefused(String token) {
        SsfReceiverAuthenticator.Result result = authenticate(token);
        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.refused()).isTrue();
    }

    private SsfReceiverAuthenticator.Result authenticate(String token) {
        return this.authenticator.authenticate(TRANSMITTER, "Bearer " + token);
    }

    /**
     * An access token as RFC 9068 has it, of a client that got it for itself, for the
     * transmitter and with the scope to manage streams, changed by the test.
     */
    private static String token(RSAKey key, String issuer, Consumer<JWTClaimsSet.Builder> change) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer(issuer)
            .subject("ssf-client")
            .audience(TRANSMITTER)
            .claim("client_id", "ssf-client")
            .claim("scope", "ssf.manage")
            .issueTime(new Date())
            .expirationTime(Date.from(Instant.now().plusSeconds(300)));
        change.accept(claims);
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

}
