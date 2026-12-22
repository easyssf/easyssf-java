package org.easyssf.transmitter;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.caep.SsfCaepEventKind;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.risc.SsfRiscEvent;
import org.easyssf.core.risc.SsfRiscEventKind;
import org.easyssf.core.scim.SsfScimEvent;
import org.easyssf.core.scim.SsfScimOperation;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.core.subject.SubjectCompatibilityMode;
import org.easyssf.receiver.http.SsfHttpResponse;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.set.SsfSetFactory;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * SETs built and signed by the transmitter, read by the verifier and the event types of
 * the receiver.
 */
class SsfSetRoundTripTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final String AUDIENCE = "https://receiver.example";

    private static final Map<String, Object> USER = SsfSubjectIdentifiers.issSub("https://idp.example", "user-1");

    private final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private final SsfSetFactory factory = new SsfSetFactory();

    private NimbusSsfSetVerifier verifier(NimbusSsfSetSigner signer) {
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(ISSUER, () -> ISSUER + "/jwks",
                (request) -> new SsfHttpResponse(200, Map.of("Content-Type", List.of("application/json")),
                        JSONObjectUtils.toJSONString(signer.jwkSet())));
        verifier.setExpectedAudience(AUDIENCE);
        return verifier;
    }

    private SsfEventToken roundTrip(String eventType, Map<String, Object> subjectId, Map<String, Object> payload) {
        SsfEventToken built = this.factory.create(ISSUER, List.of(AUDIENCE), eventType, subjectId, payload, "txn-1");
        return verifier(this.signer).verify(this.signer.sign(built.claims()));
    }

    @Test
    void setOfAnotherKeyIsRejected() {
        SsfEventToken built = this.factory.create(ISSUER, List.of(AUDIENCE), "CaepSessionRevoked", USER, null, null);
        String set = NimbusSsfSetSigner.generate().sign(built.claims());
        assertThatExceptionOfType(SsfSetVerificationException.class)
            .isThrownBy(() -> verifier(this.signer).verify(set));
    }

    @Test
    void legacySetIsRejectedByStrictReceiver() {
        this.factory.setSubjectCompatibilityMode(SubjectCompatibilityMode.LEGACY);
        SsfEventToken built = this.factory.create(ISSUER, List.of(AUDIENCE), "CaepSessionRevoked", USER, null, null);
        assertThat(built.claims()).doesNotContainKey("sub_id");
        assertThat(built.subjectId()).isNull();
        String set = this.signer.sign(built.claims());
        assertThatExceptionOfType(SsfSetVerificationException.class)
            .isThrownBy(() -> verifier(this.signer).verify(set));

        NimbusSsfSetVerifier legacy = verifier(this.signer);
        legacy.setSubjectCompatibilityMode(SubjectCompatibilityMode.LEGACY);
        SsfEventToken verified = legacy.verify(set);
        assertThat(verified.events().get(SsfEventTypes.CAEP_SESSION_REVOKED)).asInstanceOf(MAP)
            .containsEntry("subject", USER);
    }

    @Test
    void setHasTheHeaderAndClaimsOfTheProfile() throws Exception {
        SsfEventToken built = this.factory.create(ISSUER, List.of(AUDIENCE), "CaepSessionRevoked", USER, null, "txn-1");
        SignedJWT jwt = SignedJWT.parse(this.signer.sign(built.claims()));
        assertThat(jwt.getHeader().getType().getType()).isEqualTo("secevent+jwt");
        assertThat(jwt.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
        assertThat(jwt.getHeader().getKeyID()).isNotBlank();
        // SSF 1.0, section 4.1: no sub and no exp
        assertThat(jwt.getJWTClaimsSet().getClaims()).containsOnlyKeys("iss", "jti", "iat", "aud", "txn", "sub_id",
                "events");
        assertThat(this.signer.jwkSet()).containsOnlyKeys("keys");
        assertThat(JSONObjectUtils.toJSONString(this.signer.jwkSet())).doesNotContain("\"d\"");
    }

    @Test
    void caepEventIsReadByTheReceiver() {
        Instant now = Instant.ofEpochSecond(Instant.now().getEpochSecond());
        SsfEventToken verified = roundTrip("CaepSessionRevoked", USER, Map.of("event_timestamp", now.getEpochSecond(),
                "initiating_entity", "admin", "reason_admin", Map.of("en", "Policy violation")));

        assertThat(verified.iss()).isEqualTo(ISSUER);
        assertThat(verified.aud()).containsExactly(AUDIENCE);
        assertThat(verified.txn()).isEqualTo("txn-1");
        assertThat(SsfSubject.from(verified.subjectId()).subject()).isEqualTo("user-1");
        List<SsfCaepEvent> events = SsfCaepEvent.in(verified);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).kind()).isEqualTo(SsfCaepEventKind.SESSION_REVOKED);
        assertThat(events.get(0).eventTimestamp()).isEqualTo(now);
        assertThat(events.get(0).initiatingEntity()).isEqualTo("admin");
        assertThat(events.get(0).reasonAdmin()).containsEntry("en", "Policy violation");
    }

    @Test
    void riscEventIsReadByTheReceiver() {
        SsfEventToken verified = roundTrip("RiscAccountDisabled", USER, Map.of("reason", "hijacking"));

        List<SsfRiscEvent> events = SsfRiscEvent.in(verified);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).kind()).isEqualTo(SsfRiscEventKind.ACCOUNT_DISABLED);
        assertThat(events.get(0).reason()).isEqualTo("hijacking");
    }

    @Test
    void scimEventIsReadByTheReceiver() {
        SsfEventToken verified = roundTrip(SsfEventTypes.SCIM_PROV_DEACTIVATE,
                SsfSubjectIdentifiers.scim("/Users/2b2f880af6674ac284bae9381673d462"), Map.of());

        List<SsfScimEvent> events = SsfScimEvent.in(verified);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).operation()).isEqualTo(SsfScimOperation.DEACTIVATE);
        assertThat(events.get(0).subject().id()).isEqualTo("2b2f880af6674ac284bae9381673d462");
    }

    @Test
    void verificationEventIsReadByTheReceiver() {
        SsfEventToken verified = roundTrip(SsfEventTypes.SSF_STREAM_VERIFICATION,
                SsfSubjectIdentifiers.opaque("stream-1"), Map.of("state", "abc"));

        assertThat(verified.subjectId()).containsEntry("format", "opaque").containsEntry("id", "stream-1");
        assertThat(verified.events().get(SsfEventTypes.SSF_STREAM_VERIFICATION)).asInstanceOf(MAP)
            .containsEntry("state", "abc");
    }

    private static final org.assertj.core.api.InstanceOfAssertFactory<Map, org.assertj.core.api.MapAssert<Object, Object>> MAP = org.assertj.core.api.InstanceOfAssertFactories.MAP;

}
