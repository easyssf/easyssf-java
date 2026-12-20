package org.easyssf.receiver.set;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SubjectCompatibilityMode;
import org.easyssf.receiver.http.JdkSsfHttpClient;
import org.easyssf.receiver.http.SsfHttpResponse;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.easyssf.core.event.SsfSubjectIdentifiers.complex;
import static org.easyssf.core.event.SsfSubjectIdentifiers.issSub;
import static org.easyssf.core.event.SsfSubjectIdentifiers.opaque;

class NimbusSsfSetVerifierTests {

    private static final JOSEObjectType SECEVENT = new JOSEObjectType("secevent+jwt");

    private static final TestTransmitter transmitter = new TestTransmitter();

    private NimbusSsfSetVerifier verifier;

    @BeforeEach
    void setUp() {
        transmitter.publishJwks(transmitter.key());
        this.verifier = verifier(transmitter.jwksUri());
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
    }

    private static NimbusSsfSetVerifier verifier(String jwksUri) {
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(), () -> jwksUri,
                new JdkSsfHttpClient());
        verifier.setExpectedAudience(TestTransmitter.AUDIENCE);
        return verifier;
    }

    @Test
    void verifiesSet() {
        JWTClaimsSet claims = sessionRevoked().claim("txn", "txn-1").build();
        SsfEventToken eventToken = this.verifier.verify(transmitter.signSet(claims));
        assertThat(eventToken.jti()).isEqualTo(claims.getJWTID());
        assertThat(eventToken.iss()).isEqualTo(transmitter.issuer());
        assertThat(eventToken.iat()).isEqualTo(claims.getIssueTime().toInstant().truncatedTo(ChronoUnit.SECONDS));
        assertThat(eventToken.aud()).containsExactly(TestTransmitter.AUDIENCE);
        assertThat(eventToken.events()).containsOnlyKeys(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(eventToken.subjectId()).containsEntry("format", "complex");
        assertThat(eventToken.txn()).isEqualTo("txn-1");
        assertThat(eventToken.claims()).containsKeys("iss", "jti", "iat", "aud", "events", "sub_id", "txn");
    }

    @Test
    void rejectsMalformedSet() {
        assertRejected("not-a-jwt", SsfSetVerificationException.INVALID_REQUEST);
    }

    @Test
    void rejectsSetSignedWithUnknownKey() {
        RSAKey otherKey = TestTransmitter.generateKey(2048, transmitter.key().getKeyID());
        assertRejected(TestTransmitter.sign(otherKey, SECEVENT, sessionRevoked().build()),
                SsfSetVerificationException.INVALID_KEY);
    }

    @Test
    void rejectsUnsignedSet() {
        String unsigned = new com.nimbusds.jwt.PlainJWT(sessionRevoked().build()).serialize();
        assertRejected(unsigned, SsfSetVerificationException.INVALID_REQUEST);
    }

    @Test
    void rejectsAlgorithmThatIsNotAccepted() {
        String set = TestTransmitter.sign(transmitter.key(), JWSAlgorithm.RS512, SECEVENT, sessionRevoked().build());
        this.verifier.setAcceptedAlgorithms(Set.of("RS256"));
        assertRejected(set, SsfSetVerificationException.INVALID_KEY);
        this.verifier = verifier(transmitter.jwksUri());
        this.verifier.setAcceptedAlgorithms(Set.of("RS256", "RS512"));
        assertThat(this.verifier.verify(set)).isNotNull();
    }

    @Test
    void rejectsAcceptedAlgorithmThatIsNotTheOneTheStreamIsSignedWith() {
        // openid/sharedsignals#355, "Signing Algorithm": only the set_signing_alg of the
        // stream, not whatever the receiver can verify
        String rs256 = TestTransmitter.sign(transmitter.key(), JWSAlgorithm.RS256, SECEVENT, sessionRevoked().build());
        String ps256 = TestTransmitter.sign(transmitter.key(), JWSAlgorithm.PS256, SECEVENT, sessionRevoked().build());
        this.verifier.setStreamSigningAlgorithms(() -> List.of("PS256"));
        assertThatExceptionOfType(SsfSetVerificationException.class).isThrownBy(() -> this.verifier.verify(rs256))
            .satisfies((ex) -> assertThat(ex.getErrorCode()).isEqualTo(SsfSetVerificationException.INVALID_KEY))
            .withMessageContaining("RS256")
            .withMessageContaining("PS256");
        assertThat(this.verifier.verify(ps256)).isNotNull();
        // during a change the previous algorithm as well
        this.verifier.setStreamSigningAlgorithms(() -> List.of("PS256", "RS256"));
        assertThat(this.verifier.verify(rs256)).isNotNull();
        // a stream without set_signing_alg narrows nothing down
        this.verifier.setStreamSigningAlgorithms(List::of);
        assertThat(this.verifier.verify(rs256)).isNotNull();
    }

    @Test
    void algorithmOfTheStreamStillHasToBeAccepted() {
        String set = TestTransmitter.sign(transmitter.key(), JWSAlgorithm.PS256, SECEVENT, sessionRevoked().build());
        this.verifier.setAcceptedAlgorithms(Set.of("RS256"));
        this.verifier.setStreamSigningAlgorithms(() -> List.of("PS256"));
        assertRejected(set, SsfSetVerificationException.INVALID_KEY);
    }

    @Test
    void rejectsAlgorithmOn256BitCurveUnlessItIsAskedFor() throws Exception {
        // draft-jones-jose-update-alg-recommendations-00, section 3.1: ES256 is
        // deprecated
        ECKey key = new ECKeyGenerator(Curve.P_256).keyID("p-256").generate();
        transmitter.publishJwks(List.of(key));
        String set = sign(key, JWSAlgorithm.ES256);
        assertRejected(set, SsfSetVerificationException.INVALID_KEY);
        this.verifier = verifier(transmitter.jwksUri());
        this.verifier.setAcceptedAlgorithms(Set.of("ES256"));
        assertThat(this.verifier.verify(set)).isNotNull();
    }

    @Test
    void rejectsSymmetricAndUnknownAlgorithms() {
        assertThatIllegalArgumentException().isThrownBy(() -> this.verifier.setAcceptedAlgorithms(Set.of("HS256")));
        assertThatIllegalArgumentException().isThrownBy(() -> this.verifier.setAcceptedAlgorithms(Set.of("none")));
        assertThatIllegalArgumentException().isThrownBy(() -> this.verifier.setAcceptedAlgorithms(Set.of()));
    }

    @Test
    void acceptsRsaAndTheLargerCurvesByDefault() throws Exception {
        assertThat(NimbusSsfSetVerifier.DEFAULT_ACCEPTED_ALGORITHMS).containsExactly("RS256", "RS384", "RS512", "PS256",
                "PS384", "PS512", "ES384", "ES512");
        for (JWSAlgorithm algorithm : List.of(JWSAlgorithm.RS256, JWSAlgorithm.RS384, JWSAlgorithm.RS512,
                JWSAlgorithm.PS256, JWSAlgorithm.PS384, JWSAlgorithm.PS512)) {
            String set = TestTransmitter.sign(transmitter.key(), algorithm, SECEVENT, sessionRevoked().build());
            assertThat(this.verifier.verify(set)).as(algorithm.getName()).isNotNull();
        }
        ECKey p384 = new ECKeyGenerator(Curve.P_384).keyID("p-384").generate();
        ECKey p521 = new ECKeyGenerator(Curve.P_521).keyID("p-521").generate();
        transmitter.publishJwks(List.of(p384, p521));
        this.verifier = verifier(transmitter.jwksUri());
        assertThat(this.verifier.verify(sign(p384, JWSAlgorithm.ES384))).isNotNull();
        assertThat(this.verifier.verify(sign(p521, JWSAlgorithm.ES512))).isNotNull();
    }

    private static String sign(ECKey key, JWSAlgorithm algorithm) throws Exception {
        SignedJWT set = new SignedJWT(new JWSHeader.Builder(algorithm).type(SECEVENT).keyID(key.getKeyID()).build(),
                sessionRevoked().build());
        set.sign(new ECDSASigner(key));
        return set.serialize();
    }

    @Test
    void rejectsSigningKeyBelowMinimumSize() {
        RSAKey weakKey = TestTransmitter.generateKey(1024, "weak-key");
        transmitter.publishJwks(weakKey);
        String set = TestTransmitter.sign(weakKey, SECEVENT, sessionRevoked().build());
        assertRejected(set, SsfSetVerificationException.INVALID_KEY);
        this.verifier = verifier(transmitter.jwksUri());
        this.verifier.setMinRsaKeySize(0);
        assertThat(this.verifier.verify(set)).isNotNull();
    }

    @Test
    void rejectsSetThatIsNotTypedAsSecurityEvent() {
        String set = TestTransmitter.sign(transmitter.key(), JOSEObjectType.JWT, sessionRevoked().build());
        assertRejected(set, SsfSetVerificationException.INVALID_REQUEST);
        this.verifier = verifier(transmitter.jwksUri());
        this.verifier.setRequireTypeHeader(false);
        assertThat(this.verifier.verify(set)).isNotNull();
    }

    @Test
    void rejectsAccessTokenPresentedAsSet() {
        assertRejected(transmitter.accessToken("alice", "session-1", Instant.now()),
                SsfSetVerificationException.INVALID_REQUEST);
    }

    @Test
    void rejectsSetOfAnotherIssuer() {
        assertRejected(transmitter.signSet(sessionRevoked().issuer("https://other.example").build()),
                SsfSetVerificationException.INVALID_ISSUER);
    }

    @Test
    void rejectsSetForAnotherAudience() {
        assertRejected(transmitter.signSet(sessionRevoked().audience("https://other.example").build()),
                SsfSetVerificationException.INVALID_AUDIENCE);
    }

    @Test
    void acceptsAnyAudienceWhenNoneIsExpected() {
        this.verifier.setExpectedAudience(null);
        assertThat(
                this.verifier.verify(transmitter.signSet(sessionRevoked().audience("https://other.example").build())))
            .isNotNull();
    }

    @Test
    void rejectsSetWithoutRequiredClaims() {
        assertRejected(transmitter.signSet(sessionRevoked().jwtID(null).build()),
                SsfSetVerificationException.INVALID_REQUEST);
        assertRejected(transmitter.signSet(sessionRevoked().issueTime(null).build()),
                SsfSetVerificationException.INVALID_REQUEST);
        assertRejected(transmitter.signSet(sessionRevoked().claim("events", null).build()),
                SsfSetVerificationException.INVALID_REQUEST);
    }

    @Test
    void rejectsSetWithoutTopLevelSubjectUnlessAllowed() {
        // the subject in the event payload, as in earlier SSF drafts
        Map<String, Object> event = Map.of("subject", complex(issSub(transmitter.issuer(), "alice"), opaque("s-1")),
                "event_timestamp", Instant.now().getEpochSecond());
        String legacy = transmitter.signSet(transmitter.setClaims("CaepSessionRevoked", null, event).build());
        assertRejected(legacy, SsfSetVerificationException.INVALID_REQUEST);
        assertRejected(transmitter.signSet(sessionRevoked().claim("sub_id", Map.of()).build()),
                SsfSetVerificationException.INVALID_REQUEST);

        this.verifier.setSubjectCompatibilityMode(SubjectCompatibilityMode.LEGACY);
        assertThat(this.verifier.verify(legacy).subjectId()).isNull();
    }

    @Test
    void rejectsSetIssuedInTheFuture() {
        Date future = Date.from(Instant.now().plusSeconds(600));
        assertRejected(transmitter.signSet(sessionRevoked().issueTime(future).build()),
                SsfSetVerificationException.INVALID_REQUEST);
    }

    @Test
    void unreachableJwkSetIsReportedAsUnavailable() {
        NimbusSsfSetVerifier verifier = verifier(transmitter.issuer() + "/missing-jwks");
        String set = transmitter.signSet(sessionRevoked().build());
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(() -> verifier.verify(set));
    }

    @Test
    void rejectsSetWithAJtiTheStoresCannotKeep() {
        assertRejected(transmitter.signSet(sessionRevoked().jwtID("j".repeat(256)).build()),
                SsfSetVerificationException.INVALID_REQUEST);
        assertThat(this.verifier.verify(transmitter.signSet(sessionRevoked().jwtID("j".repeat(255)).build())))
            .isNotNull();
    }

    @Test
    void knowsItsIssuerOnly() {
        assertThat(this.verifier.knowsIssuer(transmitter.issuer())).isTrue();
        assertThat(this.verifier.knowsIssuer("https://made-up.example")).isFalse();
        assertThat(this.verifier.knowsIssuer(null)).isFalse();
    }

    @Test
    void setsAreNotRejectedWhileTheJwkSetCannotBeRetrieved() {
        // Nimbus fetches a JWK Set at most twice in 30 seconds and refuses further
        // fetches; during an outage that says nothing about the key of the SET
        AtomicInteger fetches = new AtomicInteger();
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(), transmitter::jwksUri,
                (request) -> {
                    fetches.incrementAndGet();
                    return new SsfHttpResponse(503, Map.of(), null);
                });
        verifier.setExpectedAudience(TestTransmitter.AUDIENCE);
        String set = transmitter.signSet(sessionRevoked().build());
        for (int i = 0; i < 5; i++) {
            assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(() -> verifier.verify(set));
        }
        // the outage does not make the receiver flood the transmitter either
        assertThat(fetches.get()).isLessThan(5);
    }

    @Test
    void setSignedWithUnknownKeyIsStillRejectedOnceTheJwkSetWasRefetched() {
        // the counterpart: here the rate limit means the key is not in a JWK Set that was
        // fetched a moment ago
        for (int i = 0; i < 5; i++) {
            RSAKey otherKey = TestTransmitter.generateKey(2048, "unknown-" + i);
            assertRejected(TestTransmitter.sign(otherKey, SECEVENT, sessionRevoked().build()),
                    SsfSetVerificationException.INVALID_KEY);
        }
    }

    private void assertRejected(String set, String errorCode) {
        assertThatExceptionOfType(SsfSetVerificationException.class).isThrownBy(() -> this.verifier.verify(set))
            .satisfies((ex) -> assertThat(ex.getErrorCode()).isEqualTo(errorCode));
    }

    private static JWTClaimsSet.Builder sessionRevoked() {
        return transmitter.setClaims("CaepSessionRevoked",
                complex(issSub(transmitter.issuer(), "alice"), opaque("session-1")));
    }

}
