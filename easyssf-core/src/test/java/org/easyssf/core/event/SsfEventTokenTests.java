package org.easyssf.core.event;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SsfEventTokenTests {

    private static Map<String, Object> claims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", "https://transmitter.example");
        claims.put("jti", "jti-1");
        claims.put("iat", 1798000000L);
        claims.put("aud", "https://receiver.example");
        claims.put("txn", "txn-1");
        claims.put("sub_id", Map.of("format", "email", "email", "user@example.com"));
        claims.put("events", Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of("event_timestamp", 1798000000L)));
        return claims;
    }

    @Test
    void claimsWithoutWhatASetHasToHaveAreRefused() {
        // RFC 8417, section 2.2
        for (String required : List.of("iss", "jti", "iat", "events")) {
            Map<String, Object> missing = claims();
            missing.remove(required);
            assertThatIllegalArgumentException().isThrownBy(() -> SsfEventToken.parse(missing))
                .withMessageContaining(required);
        }
        Map<String, Object> noEvent = claims();
        noEvent.put("events", Map.of());
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventToken.parse(noEvent));
        Map<String, Object> issuedAtAsText = claims();
        issuedAtAsText.put("iat", "2026-12-26T10:00:00Z");
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventToken.parse(issuedAtAsText));
        Map<String, Object> blankJti = claims();
        blankJti.put("jti", " ");
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventToken.parse(blankJti));
        Map<String, Object> audienceOfNumbers = claims();
        audienceOfNumbers.put("aud", List.of(1, 2));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventToken.parse(audienceOfNumbers))
            .withMessageContaining("aud");
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventToken.parse(null));
    }

    @Test
    void componentsAreWhatTheClaimsSay() {
        Map<String, Object> claims = claims();
        SsfEventToken token = SsfEventToken.parse(claims);
        assertThat(token.iss()).isEqualTo("https://transmitter.example");
        assertThat(token.jti()).isEqualTo("jti-1");
        assertThat(token.iat()).isEqualTo(Instant.ofEpochSecond(1798000000L));
        // RFC 7519, section 4.1.3: one audience may be a string
        assertThat(token.aud()).containsExactly("https://receiver.example");
        assertThat(token.txn()).isEqualTo("txn-1");
        assertThat(token.subjectId()).containsEntry("format", "email");
        assertThat(token.events()).containsOnlyKeys(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(token.claims()).isEqualTo(claims);
        assertThat(token.idempotencyKey()).isEqualTo("https://transmitter.example::jti-1");
    }

    @Test
    void whatMayBeAbsentIsReadAsAbsent() {
        Map<String, Object> claims = claims();
        claims.remove("aud");
        claims.remove("txn");
        claims.remove("sub_id");
        claims.put("iat", 1798000000.75);
        SsfEventToken token = SsfEventToken.parse(claims);
        assertThat(token.aud()).isEmpty();
        assertThat(token.txn()).isNull();
        // absent, as for a SET of the drafts whose subject is in the event
        assertThat(token.subjectId()).isNull();
        assertThat(token.iat()).isEqualTo(Instant.ofEpochSecond(1798000000L));

        claims.put("aud", List.of("a", "b"));
        claims.put("sub_id", "not-an-object");
        claims.put("txn", 7);
        SsfEventToken lenient = SsfEventToken.parse(claims);
        assertThat(lenient.aud()).containsExactly("a", "b");
        assertThat(lenient.subjectId()).isNull();
        assertThat(lenient.txn()).isNull();
    }

}
