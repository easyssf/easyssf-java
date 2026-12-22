package org.easyssf.transmitter.set;

import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.subject.SubjectCompatibilityMode;
import org.easyssf.core.support.SsfAssert;

/**
 * Builds the claims of a Security Event Token (RFC 8417) with the SSF profile (SSF 1.0,
 * section 4.1): one event per SET, the subject in the top-level {@code sub_id} claim, no
 * {@code sub} and no {@code exp}.
 */
public class SsfSetFactory {

    private InstantSource clock = InstantSource.system();

    private Supplier<String> idGenerator = () -> UUID.randomUUID().toString();

    private SubjectCompatibilityMode subjectCompatibilityMode = SubjectCompatibilityMode.STRICT_SSF_1_0;

    /**
     * Sets the clock the {@code iat} claim is read from.
     */
    public void setClock(InstantSource clock) {
        SsfAssert.notNull(clock, "clock must not be null");
        this.clock = clock;
    }

    /**
     * Sets what creates the {@code jti} of a SET, unique for the issuer (RFC 8417,
     * section 2.2). Random UUIDs by default.
     */
    public void setIdGenerator(Supplier<String> idGenerator) {
        SsfAssert.notNull(idGenerator, "idGenerator must not be null");
        this.idGenerator = idGenerator;
    }

    /**
     * Sets where the subject of a SET goes. {@link SubjectCompatibilityMode#LEGACY} puts
     * it into the {@code subject} member of the event payload, for receivers that follow
     * the drafts before SSF 1.0, and leaves the {@code sub_id} claim out.
     */
    public void setSubjectCompatibilityMode(SubjectCompatibilityMode subjectCompatibilityMode) {
        SsfAssert.notNull(subjectCompatibilityMode, "subjectCompatibilityMode must not be null");
        this.subjectCompatibilityMode = subjectCompatibilityMode;
    }

    /**
     * @param issuer the issuer of the transmitter
     * @param audience the audiences of the stream the SET is for
     * @param eventType the event type (alias or URI)
     * @param subjectId the subject identifier (RFC 9493, or a complex subject)
     * @param payload the event payload, may be {@code null}
     * @param txn the transaction the event belongs to (RFC 8417, section 2.2), may be
     * {@code null}
     * @return the SET, not signed yet; {@link SsfEventToken#claims()} is what gets signed
     */
    public SsfEventToken create(String issuer, List<String> audience, String eventType, Map<String, Object> subjectId,
            Map<String, Object> payload, String txn) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.hasText(eventType, "eventType must not be empty");
        SsfAssert.notNull(subjectId, "subjectId must not be null");
        boolean legacy = this.subjectCompatibilityMode == SubjectCompatibilityMode.LEGACY;
        String jti = this.idGenerator.get();
        // RFC 7519, section 2: a NumericDate is in seconds
        Instant iat = this.clock.instant().truncatedTo(ChronoUnit.SECONDS);

        Map<String, Object> event = new LinkedHashMap<>();
        if (legacy) {
            event.put("subject", subjectId);
        }
        if (payload != null) {
            event.putAll(payload);
        }
        Map<String, Object> events = Map.of(SsfEventTypes.resolve(eventType), event);

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("jti", jti);
        claims.put("iat", iat.getEpochSecond());
        if (audience != null && !audience.isEmpty()) {
            claims.put("aud", (audience.size() == 1) ? audience.get(0) : audience);
        }
        if (txn != null) {
            claims.put("txn", txn);
        }
        if (!legacy) {
            claims.put("sub_id", subjectId);
        }
        claims.put("events", events);
        return new SsfEventToken(jti, issuer, iat, audience, events, legacy ? null : subjectId, txn, claims);
    }

}
