package org.easyssf.receiver.set;

import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.easyssf.core.event.SsfEventFamily;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SubjectCompatibilityMode;
import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.receiver.push.SsfPushHandler;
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
import com.nimbusds.jose.util.Base64URL;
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
    void rejectsEcdsaSignatureMadeWithAKeyOfAnotherCurveThanTheOneOfTheAlgorithm() throws Exception {
        ECKey p384 = new ECKeyGenerator(Curve.P_384).keyID("p-384").generate();
        transmitter.publishJwks(List.of(p384));
        this.verifier = verifier(transmitter.jwksUri());
        // RFC 7518, section 3.4: ES512 is ECDSA with the curve P-521. Nimbus does not
        // sign such a SET, so it is signed by hand
        SignedJWT set = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES512).type(SECEVENT).keyID("p-384").build(),
                sessionRevoked().build());
        Signature signature = Signature.getInstance("SHA512withECDSAinP1363Format");
        signature.initSign(p384.toECPrivateKey());
        signature.update(set.getSigningInput());
        String labelledEs512 = new String(set.getSigningInput(), StandardCharsets.US_ASCII) + "."
                + Base64URL.encode(signature.sign());
        // a key of the curve P-384 is one for ES384 only: there is no key for this SET
        assertRejected(labelledEs512, SsfSetVerificationException.INVALID_KEY);
        assertThat(this.verifier.verify(sign(p384, JWSAlgorithm.ES384))).isNotNull();
    }

    /**
     * The claims as JSON text in which the placeholder is an escaped surrogate without
     * its pair, which no JSON writer produces (RFC 8259, section 8.2).
     */
    private static String notUnicode(JWTClaimsSet.Builder claims) {
        return claims.build().toString().replace("PLACEHOLDER", "\\uD800");
    }

    @Test
    void rejectsTextThatIsNotUnicodeWhereverItIs() {
        assertRejected(transmitter.signSet(notUnicode(sessionRevoked().jwtID("PLACEHOLDER"))),
                SsfSetVerificationException.INVALID_REQUEST);
        // in a claim the verifier does not read
        assertRejected(transmitter.signSet(notUnicode(sessionRevoked().claim("txn", "txn-PLACEHOLDER"))),
                SsfSetVerificationException.INVALID_REQUEST);
        // inside an event, as a value and as the name of a member
        assertRejected(
                transmitter.signSet(notUnicode(transmitter.setClaims("CaepSessionRevoked", opaque("session-1"),
                        Map.of("reason_admin", Map.of("en", List.of("PLACEHOLDER")))))),
                SsfSetVerificationException.INVALID_REQUEST);
        assertRejected(
                transmitter.signSet(notUnicode(
                        transmitter.setClaims("CaepSessionRevoked", opaque("session-1"), Map.of("PLACEHOLDER", 1)))),
                SsfSetVerificationException.INVALID_REQUEST);
    }

    @Test
    void rejectsJtiThatHoldsNul() {
        // Unicode and valid in JSON as \u0000, but PostgreSQL keeps it in no text column
        assertRejected(transmitter.signSet(sessionRevoked().jwtID("order-\u0000-1").build()),
                SsfSetVerificationException.INVALID_REQUEST);
    }

    @Test
    void acceptsEscapedSurrogatesThatAreAPair() {
        String claims = sessionRevoked().claim("txn", "PLACEHOLDER")
            .build()
            .toString()
            .replace("PLACEHOLDER", "\\uD83D\\uDE00");
        assertThat(this.verifier.verify(transmitter.signSet(claims)).txn()).isEqualTo("\uD83D\uDE00");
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
    void rejectsSetWithAnEventThatHasNoType() {
        // RFC 8417, section 2.2: the name of a member of events is a URI. An empty one
        // next to a real event must not get as far as the handlers
        for (String name : List.of("", "  ")) {
            Map<String, Object> events = new LinkedHashMap<>();
            events.put(name, Map.of());
            events.put(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of());
            assertRejected(transmitter.signSet(sessionRevoked().claim("events", events).build()),
                    SsfSetVerificationException.INVALID_REQUEST);
        }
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
    void rejectsSetThatIsOlderThanItMayBe() {
        String hourOld = transmitter
            .signSet(sessionRevoked().issueTime(Date.from(Instant.now().minusSeconds(3600))).build());
        // any age unless a policy says otherwise
        assertThat(this.verifier.verify(hourOld)).isNotNull();

        this.verifier.addPolicy(SsfSetMaxAgePolicy.of(Duration.ofMinutes(30)));
        assertRejected(hourOld, SsfSetVerificationException.INVALID_REQUEST);
        assertThat(this.verifier.verify(transmitter.signSet(sessionRevoked().build()))).isNotNull();
    }

    @Test
    void setIsHeldToTheAgeOfItsEventTypeThenOfItsFamilyThenOfAll() {
        Instant now = Instant.parse("2026-06-01T12:00:00Z");
        SsfSetMaxAgePolicy policy = SsfSetMaxAgePolicy.builder()
            .maxAge(Duration.ofHours(6))
            .maxAge(SsfEventFamily.CAEP, Duration.ofHours(1))
            .maxAge("CaepSessionRevoked", Duration.ofMinutes(5))
            .clock(Clock.fixed(now, ZoneOffset.UTC))
            .build();
        assertThat(policy.maxAgeOf(SsfEventTypes.CAEP_SESSION_REVOKED)).isEqualTo(Duration.ofMinutes(5));
        assertThat(policy.maxAgeOf("CaepCredentialChange")).isEqualTo(Duration.ofHours(1));
        assertThat(policy.maxAgeOf("RiscAccountDisabled")).isEqualTo(Duration.ofHours(6));
        assertThat(policy.maxAgeOf("https://events.example/custom")).isEqualTo(Duration.ofHours(6));

        policy.check(token(now.minusSeconds(299), "CaepSessionRevoked"));
        assertRefused(policy, token(now.minusSeconds(301), "CaepSessionRevoked"), "CaepSessionRevoked");
        policy.check(token(now.minusSeconds(3599), "CaepCredentialChange"));
        assertRefused(policy, token(now.minusSeconds(3601), "CaepCredentialChange"), "CaepCredentialChange");
        policy.check(token(now.minusSeconds(3601), "RiscAccountDisabled"));
        assertRefused(policy, token(now.minus(Duration.ofHours(7)), "RiscAccountDisabled"), "RiscAccountDisabled");
        // a SET with several events is held to the shortest of their ages
        assertRefused(policy, token(now.minusSeconds(301), "RiscAccountDisabled", "CaepSessionRevoked"),
                "CaepSessionRevoked");

        // nothing said of an event: any age
        SsfSetMaxAgePolicy caepOnly = SsfSetMaxAgePolicy.builder()
            .maxAge(SsfEventFamily.CAEP, Duration.ofHours(1))
            .clock(Clock.fixed(now, ZoneOffset.UTC))
            .build();
        assertThat(caepOnly.maxAgeOf("RiscAccountDisabled")).isNull();
        caepOnly.check(token(now.minus(Duration.ofDays(30)), "RiscAccountDisabled"));
        assertThat(caepOnly.isEmpty()).isFalse();

        // the event types of a profile the library has no family for, by what their URIs
        // start with: the longest start counts, and an event type comes before it
        String wise = "https://schemas.openid.net/secevent/wise/event-type/";
        SsfSetMaxAgePolicy byNamespace = SsfSetMaxAgePolicy.builder()
            .maxAge(Duration.ofHours(6))
            .maxAgeOfNamespace("https://schemas.openid.net/secevent/", Duration.ofHours(2))
            .maxAgeOfNamespace(wise, Duration.ofMinutes(10))
            .maxAge(wise + "credential-compromised", Duration.ofMinutes(1))
            .clock(Clock.fixed(now, ZoneOffset.UTC))
            .build();
        assertThat(byNamespace.maxAgeOf(wise + "workload-disabled")).isEqualTo(Duration.ofMinutes(10));
        assertThat(byNamespace.maxAgeOf(wise + "credential-compromised")).isEqualTo(Duration.ofMinutes(1));
        assertThat(byNamespace.maxAgeOf("CaepSessionRevoked")).isEqualTo(Duration.ofHours(2));
        assertThat(byNamespace.maxAgeOf("https://events.example/custom")).isEqualTo(Duration.ofHours(6));
        assertRefused(byNamespace, token(now.minusSeconds(601), wise + "workload-disabled"), "workload-disabled");

        // by the names a configuration has: a family, the start of URIs, an event type
        // a family of the application among them, here the one of a profile that is a
        // draft
        SsfEventFamily.register("wise", wise);
        SsfSetMaxAgePolicy byName = SsfSetMaxAgePolicy.builder()
            .maxAgeOf("caep", Duration.ofHours(1))
            .maxAgeOf("WISE", Duration.ofMinutes(30))
            .maxAgeOf("https://events.example/billing/", Duration.ofMinutes(20))
            .maxAgeOf("urn:example:events:", Duration.ofMinutes(15))
            .maxAgeOf("CaepSessionRevoked", Duration.ofMinutes(5))
            .build();
        assertThat(byName.maxAgeOf("CaepCredentialChange")).isEqualTo(Duration.ofHours(1));
        assertThat(byName.maxAgeOf(wise + "workload-disabled")).isEqualTo(Duration.ofMinutes(30));
        assertThat(byName.maxAgeOf("https://events.example/billing/invoice-paid")).isEqualTo(Duration.ofMinutes(20));
        assertThat(byName.maxAgeOf("urn:example:events:thing")).isEqualTo(Duration.ofMinutes(15));
        assertThat(byName.maxAgeOf("CaepSessionRevoked")).isEqualTo(Duration.ofMinutes(5));
        assertThat(byName.maxAgeOf("RiscAccountDisabled")).isNull();
        // a configuration does not always keep the case of an alias
        assertThat(SsfSetMaxAgePolicy.builder()
            .maxAgeOf("caepsessionrevoked", Duration.ofMinutes(5))
            .build()
            .maxAgeOf(SsfEventTypes.CAEP_SESSION_REVOKED)).isEqualTo(Duration.ofMinutes(5));
        // and a name that is no event type would be a limit for nothing
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfSetMaxAgePolicy.builder().maxAgeOf("CaepSesionRevoked", Duration.ofMinutes(5)))
            .withMessageContaining("CaepSesionRevoked");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfSetMaxAgePolicy.builder().maxAge("NoSuchAlias", Duration.ofMinutes(5)));
        // nor is what ends like a namespace and is the start of no URI
        for (String noNamespace : List.of("foo/", "/", ":", "caep events:", "1abc:")) {
            assertThatIllegalArgumentException()
                .isThrownBy(() -> SsfSetMaxAgePolicy.builder().maxAgeOf(noNamespace, Duration.ofMinutes(5)))
                .withMessageContaining(noNamespace);
            assertThatIllegalArgumentException()
                .isThrownBy(() -> SsfSetMaxAgePolicy.builder().maxAgeOfNamespace(noNamespace, Duration.ofMinutes(5)));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> SsfSetMaxAgePolicy.builder()
            .maxAgeOfNamespace("schemas.openid.net/secevent/", Duration.ofMinutes(5)));
        assertThat(SsfSetVerificationException.ACCESS_DENIED).isEqualTo("access_denied");
        assertThat(SsfSetVerificationException.AUTHENTICATION_FAILED).isEqualTo("authentication_failed");
        assertThat(SsfSetMaxAgePolicy.builder().build().isEmpty()).isTrue();
        assertThatIllegalArgumentException().isThrownBy(() -> SsfSetMaxAgePolicy.of(Duration.ZERO));
    }

    /**
     * What an application demands of a SET by its own rules is a policy too, and a SET it
     * refuses is refused with its error.
     */
    @Test
    void policyOfTheApplicationIsAskedAboutAVerifiedSet() {
        List<String> asked = new ArrayList<>();
        this.verifier.addPolicy((eventToken) -> {
            asked.add(eventToken.jti());
            if (eventToken.events().containsKey(SsfEventTypes.CAEP_CREDENTIAL_CHANGE)) {
                throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_REQUEST,
                        "No credential changes from this transmitter");
            }
        });
        assertThat(this.verifier.verify(transmitter.signSet(sessionRevoked().build()))).isNotNull();
        assertRejected(transmitter.signSet(transmitter.setClaims("CaepCredentialChange", opaque("user-1")).build()),
                SsfSetVerificationException.INVALID_REQUEST);
        assertThat(asked).hasSize(2);
        // not about one that is no SET of the transmitter
        assertRejected(transmitter.signSet(sessionRevoked().issuer("https://other.example").build()),
                SsfSetVerificationException.INVALID_ISSUER);
        assertThat(asked).hasSize(2);
    }

    /**
     * A verifier that has no way of its own to take policies gets them around it.
     */
    @Test
    void policiesAreAskedAboutWhatAnotherVerifierHasVerified() {
        SsfSetVerifier other = new SsfSetVerifier() {
            @Override
            public SsfEventToken verify(String encodedSet) {
                return token(Instant.now(), encodedSet);
            }

            @Override
            public boolean knowsIssuer(String issuer) {
                return "https://transmitter.example".equals(issuer);
            }
        };
        List<String> asked = new ArrayList<>();
        SsfSetVerifier verifier = other.withPolicies(List.of((eventToken) -> asked.add("first"), (eventToken) -> {
            asked.add("second");
            if (eventToken.events().containsKey(SsfEventTypes.CAEP_CREDENTIAL_CHANGE)) {
                throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_REQUEST, "refused");
            }
        }));
        assertThat(verifier.verify("CaepSessionRevoked")).isNotNull();
        assertThat(asked).containsExactly("first", "second");
        assertThatExceptionOfType(SsfSetVerificationException.class)
            .isThrownBy(() -> verifier.verify("CaepCredentialChange"))
            .withMessage("refused");
        assertThat(verifier.knowsIssuer("https://transmitter.example")).isTrue();
        assertThat(verifier.knowsIssuer("https://other.example")).isFalse();
        // nothing to ask: the verifier as it is
        assertThat(other.withPolicies(List.of())).isSameAs(other);
        assertThat(this.verifier.getPolicies()).isEmpty();
        // and a policy of the verifier of the library is taken away again
        SsfSetPolicy never = (eventToken) -> {
            throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_REQUEST, "never");
        };
        this.verifier.addPolicy(never);
        assertThat(this.verifier.getPolicies()).containsExactly(never);
        assertRejected(transmitter.signSet(sessionRevoked().build()), SsfSetVerificationException.INVALID_REQUEST);
        assertThat(this.verifier.removePolicy(never)).isTrue();
        assertThat(this.verifier.removePolicy(never)).isFalse();
        assertThat(this.verifier.verify(transmitter.signSet(sessionRevoked().build()))).isNotNull();
    }

    private static SsfEventToken token(Instant issuedAt, String... eventTypes) {
        Map<String, Object> events = new LinkedHashMap<>();
        for (String eventType : eventTypes) {
            events.put(SsfEventTypes.resolve(eventType), Map.of());
        }
        return SsfEventToken.parse(Map.of("iss", "https://transmitter.example", "jti", "jti-1", "iat",
                issuedAt.getEpochSecond(), "aud", "receiver", "events", events));
    }

    private static void assertRefused(SsfSetPolicy policy, SsfEventToken eventToken, String strictest) {
        assertThatExceptionOfType(SsfSetVerificationException.class).isThrownBy(() -> policy.check(eventToken))
            .withMessageContaining(strictest)
            .satisfies((ex) -> assertThat(ex.getErrorCode()).isEqualTo(SsfSetVerificationException.INVALID_REQUEST));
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

    @Test
    void uncheckedJwksTransportFailureIsReportedAsUnavailable() {
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(),
                () -> transmitter.jwksUri() + "?key=receiver-secret", (request) -> {
                    throw new IllegalStateException("GET failed for " + request.uri());
                });
        verifier.setExpectedAudience(TestTransmitter.AUDIENCE);
        String set = transmitter.signSet(sessionRevoked().build());
        List<Integer> statuses = new ArrayList<>();
        try (var processor = new SsfSetProcessor(verifier, null, List.of())) {
            var handler = new SsfPushHandler(processor, (String) null);
            // Keep trying through the JWK source's rate limit. The outage still says
            // nothing about the SET when the source stops fetching the keys.
            for (int attempt = 0; attempt < 5; attempt++) {
                try {
                    statuses.add(handler.handle(null, set.getBytes(StandardCharsets.UTF_8)).status());
                }
                catch (IllegalStateException ex) {
                    statuses.add(-1); // the transport failure escaped without a response
                }
            }
        }
        assertThat(statuses).containsExactly(503, 503, 503, 503, 503);
    }

    /**
     * A transmitter changes its key while its JWK Set cannot be read. A SET of the new
     * key cannot be verified for now, which says nothing about the SET (503). A SET of
     * the key that is still kept is verified meanwhile, and that says nothing about the
     * JWK Set either: the SET of the new key is not to be refused for good (400) when it
     * comes again and Nimbus does not read the keys again that soon.
     */
    @Test
    void setOfAKeptKeyDoesNotEndAnOutageOfTheJwkSet() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean away = new java.util.concurrent.atomic.AtomicBoolean();
        JdkSsfHttpClient real = new JdkSsfHttpClient();
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(), transmitter::jwksUri,
                (request) -> {
                    if (away.get()) {
                        throw new java.io.IOException("away");
                    }
                    return real.execute(request);
                });
        verifier.setExpectedAudience(TestTransmitter.AUDIENCE);
        RSAKey rotated = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).keyID("rotated").generate();
        String ofKeptKey = transmitter.signSet(sessionRevoked().build());
        String ofNewKey = TestTransmitter.sign(rotated, SECEVENT, sessionRevoked().build());
        List<Integer> statuses = new ArrayList<>();
        try (var processor = new SsfSetProcessor(verifier, null, List.of())) {
            var handler = new SsfPushHandler(processor, (String) null);
            statuses.add(handler.handle(null, ofKeptKey.getBytes(StandardCharsets.UTF_8)).status());
            away.set(true);
            statuses.add(handler.handle(null, ofNewKey.getBytes(StandardCharsets.UTF_8)).status());
            statuses.add(handler.handle(null, ofKeptKey.getBytes(StandardCharsets.UTF_8)).status());
            statuses.add(handler.handle(null, ofNewKey.getBytes(StandardCharsets.UTF_8)).status());
        }
        assertThat(statuses).containsExactly(202, 503, 202, 503);
    }

    /**
     * The other way round: the JWK Set was read and does not have the key. That is the
     * SET's fault, also when Nimbus does not read the keys again that soon.
     */
    @Test
    void setOfAKeyThatIsNotInAJwkSetThatWasReadIsRefused() throws Exception {
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(), transmitter::jwksUri,
                new JdkSsfHttpClient());
        verifier.setExpectedAudience(TestTransmitter.AUDIENCE);
        RSAKey unknown = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).keyID("unknown").generate();
        String set = TestTransmitter.sign(unknown, SECEVENT, sessionRevoked().build());
        List<Integer> statuses = new ArrayList<>();
        try (var processor = new SsfSetProcessor(verifier, null, List.of())) {
            var handler = new SsfPushHandler(processor, (String) null);
            for (int attempt = 0; attempt < 3; attempt++) {
                statuses.add(handler.handle(null, set.getBytes(StandardCharsets.UTF_8)).status());
            }
        }
        assertThat(statuses).containsExactly(400, 400, 400);
    }

}
