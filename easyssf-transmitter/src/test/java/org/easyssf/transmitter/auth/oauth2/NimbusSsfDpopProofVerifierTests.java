package org.easyssf.transmitter.auth.oauth2;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.oauth2.AccessTokenSsfReceiverAuthenticator.AccessToken;
import org.easyssf.transmitter.contract.TestClock;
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
import com.nimbusds.jose.jwk.OctetSequenceKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DPoP proofs by the rules of RFC 9449, section 4.3: which are refused, and that a proof
 * is good once.
 */
class NimbusSsfDpopProofVerifierTests {

    private static final String URL = "https://transmitter.example/streams";

    private static final AccessToken TOKEN = new AccessToken("the-access-token", "ssf-client", Set.of("ssf.manage"),
            true, null);

    private static ECKey key;

    private static ECKey otherKey;

    private final TestClock clock = new TestClock();

    private final InMemorySsfDpopProofStore store = new InMemorySsfDpopProofStore(this.clock, 3);

    private final NimbusSsfDpopProofVerifier verifier = new NimbusSsfDpopProofVerifier(this.store, this.clock,
            Duration.ofSeconds(60));

    @BeforeAll
    static void keys() throws Exception {
        key = new ECKeyGenerator(Curve.P_256).generate();
        otherKey = new ECKeyGenerator(Curve.P_256).generate();
    }

    private boolean accepted(String proof) {
        return this.verifier.verify(proof, "POST", URL, TOKEN).isPresent();
    }

    @Test
    void whatIsNoProofIsRefused() throws Exception {
        assertThat(accepted(null)).isFalse();
        assertThat(accepted("")).isFalse();
        assertThat(accepted("not-a-jwt")).isFalse();
        assertThat(accepted("a.b.c")).isFalse();
        // RFC 9449, section 4.3, check 4: another kind of JWT
        assertThat(accepted(proof(key, key.toPublicJWK(), JOSEObjectType.JWT, (claims) -> {
        }))).isFalse();
        assertThat(accepted(proof(key, key.toPublicJWK(), null, (claims) -> {
        }))).isFalse();
        assertThat(accepted("x".repeat(20_000))).isFalse();
        assertThat(this.store.size()).isZero();
    }

    @Test
    void proofThatIsNotSignedWithTheKeyItNamesIsRefused() throws Exception {
        assertThat(accepted(proof(otherKey, key.toPublicJWK(), (claims) -> {
        }))).isFalse();
        String good = proof(key, (claims) -> {
        });
        // the claims of another proof under this signature
        String[] parts = good.split("\\.");
        String[] other = proof(key, (claims) -> claims.claim("htm", "DELETE")).split("\\.");
        assertThat(accepted(parts[0] + "." + other[1] + "." + parts[2])).isFalse();
        assertThat(this.store.size()).isZero();
    }

    @Test
    void proofWithoutAPublicAsymmetricKeyIsRefused() throws Exception {
        // check 5: no symmetric algorithm, and none. Nimbus builds no such header, so
        // these are put together by hand
        byte[] secret = new byte[32];
        String payload = Base64URL.encode(claims().build().toString()).toString();
        String symmetric = Base64URL.encode("{\"alg\":\"HS256\",\"typ\":\"dpop+jwt\",\"jwk\":"
                + new OctetSequenceKey.Builder(secret).build().toJSONString() + "}") + "." + payload;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        assertThat(accepted(
                symmetric + "." + Base64URL.encode(mac.doFinal(symmetric.getBytes(StandardCharsets.US_ASCII)))))
            .isFalse();
        assertThat(accepted(Base64URL.encode("{\"alg\":\"none\",\"typ\":\"dpop+jwt\"}") + "." + payload + "."))
            .isFalse();
        // check 7: the private key has no place in a proof, though its signature is good
        String withPrivateKey = Base64URL
            .encode("{\"alg\":\"ES256\",\"typ\":\"dpop+jwt\",\"jwk\":" + key.toJSONString() + "}") + "." + payload;
        assertThat(accepted(withPrivateKey + "." + new ECDSASigner(key).sign(new JWSHeader(JWSAlgorithm.ES256),
                withPrivateKey.getBytes(StandardCharsets.US_ASCII))))
            .isFalse();
        // no key at all
        assertThat(accepted(
                proof(new ECDSASigner(key), JWSAlgorithm.ES256, null, new JOSEObjectType("dpop+jwt"), (claims) -> {
                })))
            .isFalse();
        // an RSA key that is too short to sign anything today
        RSAKey weak = new RSAKeyGenerator(1024, true).generate();
        assertThat(accepted(proof(new RSASSASigner(weak.toPrivateKey(), true), JWSAlgorithm.RS256, weak.toPublicJWK(),
                new JOSEObjectType("dpop+jwt"), (claims) -> {
                })))
            .isFalse();
    }

    @Test
    void proofForAnotherRequestIsRefused() throws Exception {
        // check 8 and 9
        assertThat(accepted(proof(key, (claims) -> claims.claim("htm", "GET")))).isFalse();
        assertThat(accepted(proof(key, (claims) -> claims.claim("htm", "post")))).isFalse();
        assertThat(accepted(proof(key, (claims) -> claims.claim("htu", "https://transmitter.example/status"))))
            .isFalse();
        assertThat(accepted(proof(key, (claims) -> claims.claim("htu", "https://other.example/streams")))).isFalse();
        assertThat(accepted(proof(key, (claims) -> claims.claim("htu", "http://transmitter.example/streams"))))
            .isFalse();
        assertThat(accepted(proof(key, (claims) -> claims.claim("htu", "/streams")))).isFalse();
        // check 3: what a proof has to have
        for (String claim : new String[] { "jti", "htm", "htu", "iat" }) {
            assertThat(accepted(proof(key, (claims) -> claims.claim(claim, null)))).as(claim).isFalse();
        }
        assertThat(this.store.size()).isZero();
    }

    @Test
    void proofThatIsTooOldOrFromTheFutureIsRefused() throws Exception {
        // check 11
        Instant now = this.clock.instant();
        assertThat(accepted(proof(key, (claims) -> claims.issueTime(Date.from(now.minusSeconds(61)))))).isFalse();
        assertThat(accepted(proof(key, (claims) -> claims.issueTime(Date.from(now.plusSeconds(61)))))).isFalse();
        assertThat(accepted(proof(key, (claims) -> claims.issueTime(Date.from(now.minusSeconds(59)))))).isTrue();
        assertThat(accepted(proof(key, (claims) -> claims.issueTime(Date.from(now.plusSeconds(59)))))).isTrue();
    }

    @Test
    void proofIsGoodOnce() throws Exception {
        String proof = proof(key, (claims) -> {
        });
        assertThat(accepted(proof)).isTrue();
        // RFC 9449, section 11.1
        assertThat(accepted(proof)).isFalse();
        // also when it is too old to be remembered: it is too old to be accepted then
        this.clock.advance(Duration.ofSeconds(120));
        assertThat(accepted(proof)).isFalse();
        // the same jti of another key is another proof
        String jti = UUID.randomUUID().toString();
        assertThat(accepted(proof(key, (claims) -> claims.jwtID(jti)))).isTrue();
        assertThat(accepted(proof(otherKey, (claims) -> claims.jwtID(jti)))).isTrue();
        assertThat(accepted(proof(key, (claims) -> claims.jwtID(jti)))).isFalse();
    }

    @Test
    void storeThatIsFullRefusesRatherThanForgets() throws Exception {
        for (int proofs = 0; proofs < 3; proofs++) {
            assertThat(accepted(proof(key, (claims) -> {
            }))).isTrue();
        }
        assertThat(accepted(proof(key, (claims) -> {
        }))).isFalse();
        // room again once the proofs before are too old to be used
        this.clock.advance(Duration.ofSeconds(62));
        assertThat(accepted(proof(key, (claims) -> {
        }))).isTrue();
        assertThat(this.store.size()).isEqualTo(1);
    }

    /**
     * Anybody can make a proof of a key of their own. Where the token says which key it
     * is bound to, such a proof is not even remembered, so that the memory of proofs is
     * filled by the holders of tokens only.
     */
    @Test
    void proofOfAKeyTheTokenIsNotBoundToIsNotRemembered() throws Exception {
        AccessToken bound = new AccessToken("the-access-token", "ssf-client", Set.of("ssf.manage"), true,
                Map.of("jkt", key.computeThumbprint().toString()));
        for (int proofs = 0; proofs < 5; proofs++) {
            assertThat(this.verifier.verify(proof(otherKey, (claims) -> {
            }), "POST", URL, bound)).isEmpty();
        }
        assertThat(this.store.size()).isZero();
        assertThat(this.verifier.verify(proof(key, (claims) -> {
        }), "POST", URL, bound)).isPresent();
    }

    @Test
    void urlIsComparedAsItIsNormalized() throws Exception {
        // RFC 3986, section 6.2: scheme and host whatever their case, the default port
        assertThat(accepted(proof(key, (claims) -> claims.claim("htu", "HTTPS://Transmitter.Example:443/streams"))))
            .isTrue();
        // RFC 9449, section 4.2: without query and fragment
        assertThat(this.verifier.verify(proof(key, (claims) -> {
        }), "POST", "https://transmitter.example/streams", TOKEN)).isPresent();
        assertThat(accepted(proof(key, (claims) -> claims.claim("htu", URL + "?a=b")))).isTrue();
        // the path is case-sensitive
        assertThat(accepted(proof(key, (claims) -> claims.claim("htu", "https://transmitter.example/Streams"))))
            .isFalse();
    }

    @Test
    void proofOfAnRsaKeyIsAcceptedAndReturnedWithItsKeyAndClaims() throws Exception {
        RSAKey rsa = new RSAKeyGenerator(2048).generate();
        String proof = proof(new RSASSASigner(rsa), JWSAlgorithm.PS256, rsa.toPublicJWK(),
                new JOSEObjectType("dpop+jwt"), (claims) -> claims.claim("ath", "hash"));
        SsfDpopProofVerifier.Proof verified = this.verifier.verify(proof, "POST", URL, TOKEN).orElseThrow();
        assertThat(JWK.parse(verified.jwk()).computeThumbprint()).isEqualTo(rsa.computeThumbprint());
        assertThat(verified.claims()).containsEntry("ath", "hash").containsEntry("htm", "POST");
    }

    /**
     * The whole of it: a token that is bound to a key is accepted with a proof of that
     * key for this token and this request, and with nothing less (RFC 9449, section 7.1).
     */
    @Test
    void tokenBoundToAKeyIsAcceptedWithAProofOfThatKeyForThatToken() throws Exception {
        String jkt = key.computeThumbprint().toString();
        AccessTokenSsfReceiverAuthenticator authenticator = new AccessTokenSsfReceiverAuthenticator() {
            @Override
            protected AccessToken accessToken(String token, SsfAuthenticationRequest request) {
                return new AccessToken(token, "ssf-client", Set.of("ssf.manage"), true, Map.of("jkt", jkt));
            }
        };
        // every proof that is good by itself is remembered: more than the three of the
        // other tests
        authenticator.setDpopProofVerifier(new NimbusSsfDpopProofVerifier(
                new InMemorySsfDpopProofStore(this.clock, 100), this.clock, Duration.ofSeconds(60)));
        String ath = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                    MessageDigest.getInstance("SHA-256").digest("bound-token".getBytes(StandardCharsets.US_ASCII)));

        // as a bearer token, without a proof, with a proof of another key, for another
        // token
        assertThat(authenticate(authenticator, "Bearer bound-token", proof(key, (claims) -> claims.claim("ath", ath)))
            .isAuthenticated()).isFalse();
        assertThat(authenticate(authenticator, "DPoP bound-token", null).isAuthenticated()).isFalse();
        assertThat(
                authenticate(authenticator, "DPoP bound-token", proof(otherKey, (claims) -> claims.claim("ath", ath)))
                    .isAuthenticated())
            .isFalse();
        assertThat(authenticate(authenticator, "DPoP bound-token", proof(key, (claims) -> claims.claim("ath", "other")))
            .isAuthenticated()).isFalse();
        assertThat(authenticate(authenticator, "DPoP bound-token", proof(key, (claims) -> {
        })).isAuthenticated()).isFalse();

        String proof = proof(key, (claims) -> claims.claim("ath", ath));
        SsfReceiverAuthenticator.Result result = authenticate(authenticator, "DPoP bound-token", proof);
        assertThat(result.isAuthenticated()).isTrue();
        assertThat(result.receiver()).isEqualTo("ssf-client");
        // and once
        assertThat(authenticate(authenticator, "DPoP bound-token", proof).isAuthenticated()).isFalse();
    }

    /**
     * The URL of a request is compared as it was sent: a tenant whose path has an escaped
     * slash is called at a URL with {@code %2F}, and the proof names that URL.
     */
    @Test
    void proofForAUrlWithAnEscapeInItsPathFits() throws Exception {
        String jkt = key.computeThumbprint().toString();
        AccessTokenSsfReceiverAuthenticator authenticator = new AccessTokenSsfReceiverAuthenticator() {
            @Override
            protected AccessToken accessToken(String token, SsfAuthenticationRequest request) {
                return new AccessToken(token, "ssf-client", Set.of("ssf.manage"), true, Map.of("jkt", jkt));
            }
        };
        authenticator.setDpopProofVerifier(this.verifier);
        String ath = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                    MessageDigest.getInstance("SHA-256").digest("bound-token".getBytes(StandardCharsets.US_ASCII)));
        String url = "https://transmitter.example/tenants/a%2Fb/streams";
        SsfAuthenticationRequest.Builder request = SsfAuthenticationRequest
            .builder("https://transmitter.example/tenants/a%2Fb")
            .method("POST")
            .uri(java.net.URI.create(url + "?a=b"))
            .header("Authorization", "DPoP bound-token");
        // not for the URL with the slash, which is another path
        assertThat(
                authenticator
                    .authenticate(
                            request
                                .header("DPoP",
                                        proof(key,
                                                (claims) -> claims.claim("ath", ath)
                                                    .claim("htu", "https://transmitter.example/tenants/a/b/streams")))
                                .build())
                    .isAuthenticated())
            .isFalse();
        request = SsfAuthenticationRequest.builder("https://transmitter.example/tenants/a%2Fb")
            .method("POST")
            .uri(java.net.URI.create(url + "?a=b"))
            .header("Authorization", "DPoP bound-token");
        assertThat(authenticator
            .authenticate(
                    request.header("DPoP", proof(key, (claims) -> claims.claim("ath", ath).claim("htu", url))).build())
            .isAuthenticated()).isTrue();
    }

    /**
     * What else a {@code cnf} claim holds next to the thumbprint of the key: a member
     * that is no confirmation method is left aside, as Keycloak adds one that names what
     * the thumbprint is for; another confirmation method is a binding that is not checked
     * here, and a claim with no method that is known is one as well.
     */
    @Test
    void membersOfTheConfirmationThatAreNoMethodAreLeftAsideAndOtherMethodsRefused() throws Exception {
        String jkt = key.computeThumbprint().toString();
        String ath = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                    MessageDigest.getInstance("SHA-256").digest("bound-token".getBytes(StandardCharsets.US_ASCII)));

        // as Keycloak issues it
        AccessTokenSsfReceiverAuthenticator keycloak = bound(Map.of("jkt", jkt, "kc-jkt-type", "DPoP"));
        assertThat(authenticate(keycloak, "DPoP bound-token", proof(key, (claims) -> claims.claim("ath", ath)))
            .isAuthenticated()).isTrue();
        // and held to its proof as any other
        assertThat(authenticate(keycloak, "Bearer bound-token", null).isAuthenticated()).isFalse();
        assertThat(authenticate(keycloak, "DPoP bound-token", null).isAuthenticated()).isFalse();
        assertThat(authenticate(keycloak, "DPoP bound-token", proof(otherKey, (claims) -> claims.claim("ath", ath)))
            .isAuthenticated()).isFalse();

        // bound by another method as well, which nothing checks here (RFC 7800)
        for (String method : List.of("jwk", "jwe", "kid", "jku", "osc")) {
            AccessTokenSsfReceiverAuthenticator other = bound(Map.of("jkt", jkt, method, "something"));
            assertThat(authenticate(other, "DPoP bound-token", proof(key, (claims) -> claims.claim("ath", ath)))
                .isAuthenticated()).as(method).isFalse();
        }
        // and bound by nothing that is known
        AccessTokenSsfReceiverAuthenticator unknown = bound(Map.of("kc-jkt-type", "DPoP"));
        assertThat(authenticate(unknown, "DPoP bound-token", proof(key, (claims) -> claims.claim("ath", ath)))
            .isAuthenticated()).isFalse();
        assertThat(authenticate(unknown, "Bearer bound-token", null).isAuthenticated()).isFalse();
    }

    private AccessTokenSsfReceiverAuthenticator bound(Map<String, Object> confirmation) {
        AccessTokenSsfReceiverAuthenticator authenticator = new AccessTokenSsfReceiverAuthenticator() {
            @Override
            protected AccessToken accessToken(String token, SsfAuthenticationRequest request) {
                return new AccessToken(token, "ssf-client", Set.of("ssf.manage"), true, confirmation);
            }
        };
        authenticator.setDpopProofVerifier(new NimbusSsfDpopProofVerifier(
                new InMemorySsfDpopProofStore(this.clock, 100), this.clock, Duration.ofSeconds(60)));
        return authenticator;
    }

    private static SsfReceiverAuthenticator.Result authenticate(SsfReceiverAuthenticator authenticator,
            String authorization, String proof) {
        return authenticator.authenticate(SsfAuthenticationRequest.builder("https://transmitter.example")
            .method("POST")
            .uri(java.net.URI.create(URL + "?ignored=true"))
            .header("Authorization", authorization)
            .header("DPoP", proof)
            .build());
    }

    private JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().jwtID(UUID.randomUUID().toString())
            .claim("htm", "POST")
            .claim("htu", URL)
            .issueTime(Date.from(this.clock.instant()));
    }

    private String proof(ECKey signingKey, Consumer<JWTClaimsSet.Builder> change) throws Exception {
        return proof(signingKey, signingKey.toPublicJWK(), change);
    }

    private String proof(ECKey signingKey, JWK named, Consumer<JWTClaimsSet.Builder> change) throws Exception {
        return proof(signingKey, named, new JOSEObjectType("dpop+jwt"), change);
    }

    private String proof(ECKey signingKey, JWK named, JOSEObjectType type, Consumer<JWTClaimsSet.Builder> change)
            throws Exception {
        return proof(new ECDSASigner(signingKey), JWSAlgorithm.ES256, named, type, change);
    }

    private String proof(JWSSigner signer, JWSAlgorithm algorithm, JWK named, JOSEObjectType type,
            Consumer<JWTClaimsSet.Builder> change) throws Exception {
        JWTClaimsSet.Builder claims = claims();
        change.accept(claims);
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(algorithm).type(type).jwk(named).build(), claims.build());
        jwt.sign(signer);
        return jwt.serialize();
    }

}
