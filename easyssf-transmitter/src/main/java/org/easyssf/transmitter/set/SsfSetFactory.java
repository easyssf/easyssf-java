package org.easyssf.transmitter.set;

import java.time.Instant;
import java.time.InstantSource;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.easyssf.core.SsfProfile;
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

    private Supplier<String> transactionIdGenerator = () -> UUID.randomUUID().toString();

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
     * Sets what creates the {@code txn} of the SETs of one event, see
     * {@link #newTransactionId()}. Random UUIDs by default.
     */
    public void setTransactionIdGenerator(Supplier<String> transactionIdGenerator) {
        SsfAssert.notNull(transactionIdGenerator, "transactionIdGenerator must not be null");
        this.transactionIdGenerator = transactionIdGenerator;
    }

    /**
     * Creates the transaction identifier ({@code txn}, RFC 8417, section 2.2; SSF 1.0,
     * section 4.1.9) of an event. The transmitter asks once for every event it publishes
     * and once for every verification event; the SETs that one event becomes, one per
     * stream, carry the same {@code txn}, which lets a receiver of several streams tell
     * that they are about one thing.
     *
     * <p>
     * An application that has an identifier of its own for what happened, a request or
     * trace identifier, sets a {@link #setTransactionIdGenerator generator} that returns
     * it, or overrides this method. It is called on the thread that publishes the event.
     * @return the transaction identifier, {@code null} to send none
     */
    public String newTransactionId() {
        return this.transactionIdGenerator.get();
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
        return create(SsfProfile.SSF_1_0, issuer, audience, eventType, subjectId, payload, txn);
    }

    /**
     * A SET with one event in the shape of a profile. For {@link SsfProfile#SSE_CAEP}
     * that is the SET of the drafts before SSF 1.0: no {@code sub_id} and no {@code txn},
     * and the subject in the event, as the members of a complex subject, a simple subject
     * as its {@code user}.
     * @param profile the profile of the receiver the SET is for
     * @param issuer the issuer of the transmitter, the {@code iss}
     * @param audience the {@code aud}, left out if empty
     * @param eventType the event type, as URI or alias
     * @param subjectId the subject identifier (RFC 9493)
     * @param payload the members of the event, {@code null} for none
     * @param txn the transaction the SET belongs to, {@code null} for none
     */
    public SsfEventToken create(SsfProfile profile, String issuer, List<String> audience, String eventType,
            Map<String, Object> subjectId, Map<String, Object> payload, String txn) {
        return create(profile, issuer, audience, eventType, subjectId, payload, txn, null);
    }

    /**
     * A SET with one event in the shape of a profile and with a {@code jti} the caller
     * chose: the same {@code jti} for the same event, so that an event that is published
     * twice is one SET to the outbox and to the receiver (RFC 8417, section 2.2).
     * @param profile the profile of the receiver the SET is for
     * @param issuer the issuer of the transmitter, the {@code iss}
     * @param audience the {@code aud}, left out if empty
     * @param eventType the event type, as URI or alias
     * @param subjectId the subject identifier (RFC 9493)
     * @param payload the members of the event, {@code null} for none
     * @param txn the transaction the SET belongs to, {@code null} for none
     * @param id the {@code jti}, unique for the issuer; {@code null} for a new one
     */
    public SsfEventToken create(SsfProfile profile, String issuer, List<String> audience, String eventType,
            Map<String, Object> subjectId, Map<String, Object> payload, String txn, String id) {
        SsfAssert.notNull(profile, "profile must not be null");
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.hasText(eventType, "eventType must not be empty");
        SsfAssert.notNull(subjectId, "subjectId must not be null");
        boolean sse = profile == SsfProfile.SSE_CAEP;
        boolean legacy = sse || this.subjectCompatibilityMode == SubjectCompatibilityMode.LEGACY;
        String jti = (id != null) ? id : this.idGenerator.get();
        // RFC 7519, section 2: a NumericDate is in seconds
        Instant iat = this.clock.instant().truncatedTo(ChronoUnit.SECONDS);

        Map<String, Object> event = new LinkedHashMap<>();
        if (payload != null) {
            event.putAll(payload);
        }
        if (legacy) {
            event.put("subject", sse ? sseSubject(subjectId) : subjectId);
        }
        Map<String, Object> events = Map.of(SsfEventTypes.resolve(eventType), event);

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("jti", jti);
        claims.put("iat", iat.getEpochSecond());
        if (audience != null && !audience.isEmpty()) {
            claims.put("aud", (audience.size() == 1) ? audience.getFirst() : audience);
        }
        // the drafts had no transaction identifier
        String transaction = sse ? null : txn;
        if (transaction != null) {
            claims.put("txn", transaction);
        }
        if (!legacy) {
            claims.put("sub_id", subjectId);
        }
        claims.put("events", events);
        return new SsfEventToken(jti, issuer, iat, audience, events, legacy ? null : subjectId, transaction, claims);
    }

    /**
     * The subject of an event of the legacy profile: the members of a complex subject
     * side by side, and a simple subject as the {@code user}.
     */
    private static Map<String, Object> sseSubject(Map<String, Object> subjectId) {
        Map<String, Object> subject = new LinkedHashMap<>();
        if ("complex".equals(subjectId.get("format"))) {
            subjectId.forEach((member, value) -> {
                if (!"format".equals(member)) {
                    subject.put(member, value);
                }
            });
            return subject;
        }
        subject.put("user", subjectId);
        return subject;
    }

}
