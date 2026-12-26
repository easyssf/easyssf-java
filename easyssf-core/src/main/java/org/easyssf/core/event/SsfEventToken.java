package org.easyssf.core.event;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * A verified Security Event Token (SET, RFC 8417) with the SSF profile claims.
 *
 * @param jti unique identifier of the SET
 * @param iss issuer of the SET (the transmitter)
 * @param iat time the SET was issued
 * @param aud audiences of the SET, empty if the claim was absent
 * @param events event payloads keyed by event type URI
 * @param subjectId the top-level {@code sub_id} claim, {@code null} if absent
 * @param txn transaction identifier, {@code null} if absent
 * @param claims all claims of the SET
 */
public record SsfEventToken(
        String jti,
        String iss,
        Instant iat,
        List<String> aud,
        Map<String, Object> events,
        Map<String, Object> subjectId,
        String txn,
        Map<String, Object> claims
) {

    public SsfEventToken {
        aud = SsfCollections.copyOf(aud);
        events = SsfCollections.copyOf(events);
        subjectId = SsfCollections.copyOf(subjectId);
        claims = SsfCollections.copyOf(claims);
    }

    /**
     * The SET that a set of claims is: every component is read from the claims, so that
     * the two cannot disagree. For whoever has the claims and not yet the token, a
     * verifier that checked them or a transmitter that is about to sign them.
     *
     * <p>
     * Strict about what a SET has to have (RFC 8417, section 2.2): {@code iss},
     * {@code jti}, {@code iat} as a NumericDate (RFC 7519, section 2) and at least one
     * event. What may be absent is read as the record says: no {@code aud} is an empty
     * list, and no {@code sub_id} or {@code txn}, or one that is not an object or a
     * string, is {@code null}. Nothing else is checked; this does not verify a SET.
     * @param claims the claims of the SET, with {@code aud} as a string or an array of
     * strings (RFC 7519, section 4.1.3)
     * @throws IllegalArgumentException if a claim a SET has to have is missing or of
     * another type
     */
    @SuppressWarnings("unchecked")
    public static SsfEventToken parse(Map<String, Object> claims) {
        SsfAssert.notNull(claims, "claims must not be null");
        SsfAssert.isTrue(claims.get("jti") instanceof String jti && !jti.isBlank(), "jti must be a string");
        SsfAssert.isTrue(claims.get("iss") instanceof String iss && !iss.isBlank(), "iss must be a string");
        SsfAssert.isTrue(claims.get("iat") instanceof Number, "iat must be a number of seconds");
        SsfAssert.isTrue(claims.get("events") instanceof Map<?, ?> events && !events.isEmpty(),
                "events must be an object with an event at least");
        List<String> aud;
        Object audience = claims.get("aud");
        if (audience == null) {
            aud = List.of();
        }
        else if (audience instanceof String single) {
            aud = List.of(single);
        }
        else {
            SsfAssert.isTrue(
                    audience instanceof Collection<?> several && several.stream().allMatch(String.class::isInstance),
                    "aud must be a string or an array of strings");
            aud = List.copyOf((Collection<String>) audience);
        }
        Map<String, Object> subjectId = (claims.get("sub_id") instanceof Map<?, ?> map) ? (Map<String, Object>) map
                : null;
        // a NumericDate may have a fraction; a SET is issued at a second
        Instant iat = Instant.ofEpochSecond((long) Math.floor(((Number) claims.get("iat")).doubleValue()));
        return new SsfEventToken((String) claims.get("jti"), (String) claims.get("iss"), iat, aud,
                (Map<String, Object>) claims.get("events"), subjectId,
                (claims.get("txn") instanceof String txn) ? txn : null, claims);
    }

    /**
     * The key that identifies this SET across deliveries: the issuer and the {@code jti},
     * which is only unique per issuer (RFC 8417, section 2.2). A handler that has side
     * effects outside the receiver's stores uses it to make them idempotent, because a
     * SET may be handled more than once: after a handler failed, or on another instance
     * after the one that handled it died before recording the success.
     *
     * <p>
     * The two are joined with {@code ::}, so the key is not unique where an issuer or a
     * {@code jti} holds {@code ::} itself: the issuer {@code https://a} with the
     * {@code jti} {@code b::c} has the key of the issuer {@code https://a::b} with the
     * {@code jti} {@code c}. A receiver with one transmitter is not affected, nor are the
     * stores of the receiver, which keep {@link #iss()} and {@link #jti()} apart; a
     * handler that takes SETs of several transmitters whose issuers it does not choose
     * does the same.
     */
    public String idempotencyKey() {
        return this.iss + "::" + this.jti;
    }

}
