package org.easyssf.transmitter.auth.oauth2;

import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.oauth2.IssuerSsfReceiverAuthenticator.Client;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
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
            IssuerSsfReceiverAuthenticatorTests::verifier);

    IssuerSsfReceiverAuthenticatorTests() {
        this.authenticator.setReceiverRegistrations(this.registrations);
    }

    @BeforeAll
    static void keys() throws Exception {
        acmeKey = new RSAKeyGenerator(2048).keyID("acme").generate();
        globexKey = new RSAKeyGenerator(2048).keyID("globex").generate();
    }

    /**
     * What a framework brings: signature, issuer and expiry.
     */
    private static SsfAccessTokenVerifier verifier(String issuer) {
        return (token) -> {
            try {
                SignedJWT jwt = SignedJWT.parse(token);
                JWTClaimsSet claims = jwt.getJWTClaimsSet();
                Date expiry = claims.getExpirationTime();
                if (!jwt.verify(new RSASSAVerifier((ACME.equals(issuer) ? acmeKey : globexKey).toRSAPublicKey()))
                        || !issuer.equals(claims.getIssuer()) || (expiry != null && expiry.before(new Date()))) {
                    return null;
                }
                return claims.getClaims();
            }
            catch (ParseException | JOSEException ex) {
                return null;
            }
        };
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

    /**
     * RFC 9449, section 7.1: a token that is bound to a key is good with a proof of that
     * key only. An authenticator that has nothing to verify a proof with refuses it,
     * whatever comes with it, and it is no bearer token either.
     */
    @Test
    void tokenBoundToAKeyIsRefusedWhereNothingVerifiesItsProof() throws Exception {
        String bound = token(acmeKey, ACME, (claims) -> claims.claim("cnf", Map.of("jkt", "thumbprint")));
        assertRefused(bound);
        SsfReceiverAuthenticator.Result result = this.authenticator
            .authenticate(SsfAuthenticationRequest.builder(TRANSMITTER)
                .header("Authorization", "DPoP " + bound)
                .header("DPoP", "a.proof.nobody-verifies")
                .build());
        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.refused()).isTrue();

        // and with a verifier that takes the proof, the key still has to be the token's
        this.authenticator
            .setDpopProofVerifier((proof, method, targetUri, accessToken) -> Optional.of(new SsfDpopProofVerifier.Proof(
                    acmeKey.toPublicJWK().toJSONObject(), Map.of("ath", "not-the-hash-of-the-token"))));
        result = this.authenticator.authenticate(SsfAuthenticationRequest.builder(TRANSMITTER)
            .header("Authorization", "DPoP " + bound)
            .header("DPoP", "a.proof.of-another-key")
            .build());
        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.refused()).isTrue();
    }

    /**
     * The issuer of a token is read before anything is verified. An authorization server
     * whose metadata or keys cannot be read is not asked again with every token that
     * names it, by whoever sends one.
     */
    @Test
    void issuerThatCannotBeAskedIsNotAskedAgainForAMoment() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        AtomicBoolean away = new AtomicBoolean(true);
        IssuerSsfReceiverAuthenticator authenticator = new IssuerSsfReceiverAuthenticator(
                Map.of(new Client(ACME, "ssf-client"), "acme"), (issuer) -> {
                    asked.incrementAndGet();
                    if (away.get()) {
                        throw new IllegalStateException("The metadata of " + issuer + " could not be read");
                    }
                    return verifier(issuer);
                });
        String token = token(acmeKey, ACME, (claims) -> {
        });
        for (int requests = 0; requests < 5; requests++) {
            assertThat(authenticator.authenticate(TRANSMITTER, "Bearer " + token).isAuthenticated()).isFalse();
        }
        assertThat(asked).hasValue(1);

        // a verifier that throws for a token refuses that token, and no other
        IssuerSsfReceiverAuthenticator throwing = new IssuerSsfReceiverAuthenticator(
                Map.of(new Client(ACME, "ssf-client"), "acme"), (issuer) -> (bad) -> {
                    if (bad.endsWith("x")) {
                        throw new IllegalStateException("cannot tell");
                    }
                    return verifier(issuer).verify(bad);
                });
        assertThat(throwing.authenticate(TRANSMITTER, "Bearer " + token + "x").isAuthenticated()).isFalse();
        assertThat(throwing.authenticate(TRANSMITTER, "Bearer " + token).isAuthenticated()).isTrue();

        // and once it is back, after the pause
        away.set(false);
        assertThat(authenticator.authenticate(TRANSMITTER, "Bearer " + token).isAuthenticated()).isFalse();
        authenticator.setFailurePause(Duration.ZERO);
        assertThat(authenticator.authenticate(TRANSMITTER, "Bearer " + token).isAuthenticated()).isTrue();
        assertThat(asked).hasValue(2);
    }

    /**
     * The first tokens of an issuer come at the same moment, and what verifies them
     * cannot be made: it is tried once, and the requests that waited for it find the
     * pause, not their turn to try.
     */
    @Test
    void issuerThatCannotBeAskedIsAskedOnceByRequestsThatComeTogether() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        CountDownLatch allWait = new CountDownLatch(1);
        IssuerSsfReceiverAuthenticator authenticator = new IssuerSsfReceiverAuthenticator(
                Map.of(new Client(ACME, "ssf-client"), "acme"), (issuer) -> {
                    asked.incrementAndGet();
                    try {
                        allWait.await(10, TimeUnit.SECONDS);
                    }
                    catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IllegalStateException("The metadata of " + issuer + " could not be read");
                });
        String token = token(acmeKey, ACME, (claims) -> {
        });
        int requests = 8;
        ExecutorService executor = Executors.newFixedThreadPool(requests);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int request = 0; request < requests; request++) {
                results.add(executor
                    .submit(() -> authenticator.authenticate(TRANSMITTER, "Bearer " + token).isAuthenticated()));
            }
            // until all of them are past the look at the pause
            Thread.sleep(500);
            allWait.countDown();
            for (Future<Boolean> result : results) {
                assertThat(result.get(10, TimeUnit.SECONDS)).isFalse();
            }
        }
        finally {
            executor.shutdownNow();
        }
        assertThat(asked).hasValue(1);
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
