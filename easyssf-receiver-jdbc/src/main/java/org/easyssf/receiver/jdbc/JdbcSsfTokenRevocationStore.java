package org.easyssf.receiver.jdbc;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import org.easyssf.core.jdbc.SsfJdbcDuplicateKeyException;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUnicode;
import org.easyssf.receiver.revocation.SsfTokenRevocationStore;

/**
 * {@link SsfTokenRevocationStore} that keeps revocations in a database table, so that all
 * instances of a resource server reject the access tokens of a revoked session or
 * subject, whichever instance received the event. Sessions and subjects are keyed by the
 * issuer of their tokens. An issuer or an id a column cannot keep, one longer than 255
 * characters for instance, is kept as its SHA-256, so that it is revoked like any other;
 * the column {@code KIND} says which of the two a row holds that way.
 *
 * <p>
 * Checking an access token takes one query on the primary key of the table. Revocations
 * are removed after the time to live: the store deletes them when it is written to, and
 * {@link #purgeExpired()} does so on demand, see {@link JdbcSsfStoreCleanup}.
 *
 * @see JdbcSsfSchema
 */
public class JdbcSsfTokenRevocationStore implements SsfTokenRevocationStore, JdbcSsfExpiringStore {

    private static final String SESSION = "SESSION";

    private static final String SUBJECT = "SUBJECT";

    /** the length of the columns {@code ISSUER} and {@code ID} */
    private static final int MAX_LENGTH = 255;

    /** added to the kind of a row whose issuer is kept as its SHA-256 */
    private static final String ISSUER_HASHED = "/ISS";

    /** added to the kind of a row whose id is kept as its SHA-256 */
    private static final String ID_HASHED = "/ID";

    /** added to the kind of a row whose issuer and id are kept as their SHA-256 */
    private static final String BOTH_HASHED = "/ISS+ID";

    private final SsfJdbcOperations jdbc;

    private final String table;

    private final Duration ttl;

    private Clock clock = Clock.systemUTC();

    /**
     * @param jdbc used to access the database
     * @param tablePrefix the prefix of the table name, see
     * {@link JdbcSsfSchema#DEFAULT_TABLE_PREFIX}
     * @param ttl how long a revocation is kept
     * @throws IllegalStateException if the table exists and does not tell an identifier
     * from one that differs in case or accents, see
     * {@link JdbcSsfSchema#comparesIdentifiersExactly}
     */
    public JdbcSsfTokenRevocationStore(SsfJdbcOperations jdbc, String tablePrefix, Duration ttl) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.isTrue(ttl != null && ttl.isPositive(), "ttl must be positive");
        this.jdbc = jdbc;
        this.table = JdbcSsfSchema.revocationTable(tablePrefix);
        this.ttl = ttl;
        if (jdbc.tableExists(this.table)) {
            // otherwise the first access reports the missing table
            JdbcSsfSchema.requireExactIdentifiers(jdbc, this.table);
        }
    }

    public void setClock(Clock clock) {
        SsfAssert.notNull(clock, "clock must not be null");
        this.clock = clock;
    }

    @Override
    public void revokeSession(String issuer, String sessionId) {
        revoke(SESSION, issuer, sessionId, this.clock.instant());
    }

    @Override
    public void revokeSubject(String issuer, String subject, Instant revokedAt) {
        revoke(SUBJECT, issuer, subject, revokedAt);
    }

    @Override
    public int purgeExpired() {
        return this.jdbc.update("DELETE FROM " + this.table + " WHERE EXPIRES_AT <= ?",
                this.clock.instant().toEpochMilli());
    }

    private void revoke(String kind, String issuer, String id, Instant revokedAt) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.hasText(id, "id must not be empty");
        Kept keptIssuer = Kept.of(issuer);
        Kept keptId = Kept.of(id);
        kind = kind(kind, keptIssuer, keptId);
        issuer = keptIssuer.text();
        id = keptId.text();
        Instant now = this.clock.instant();
        purgeExpired();
        long expiresAt = now.plus(this.ttl).toEpochMilli();
        if (update(kind, issuer, id, revokedAt.toEpochMilli(), expiresAt)) {
            return;
        }
        try {
            this.jdbc.update(
                    "INSERT INTO " + this.table + " (KIND, ISSUER, ID, REVOKED_AT, EXPIRES_AT) VALUES (?, ?, ?, ?, ?)",
                    kind, issuer, id, revokedAt.toEpochMilli(), expiresAt);
        }
        catch (SsfJdbcDuplicateKeyException ex) {
            // revoked by another instance at the same time
            update(kind, issuer, id, revokedAt.toEpochMilli(), expiresAt);
        }
    }

    private boolean update(String kind, String issuer, String id, long revokedAt, long expiresAt) {
        int updated = this.jdbc.update("UPDATE " + this.table
                + " SET REVOKED_AT = ?, EXPIRES_AT = ? WHERE KIND = ? AND ISSUER = ? AND ID = ? AND REVOKED_AT <= ?",
                revokedAt, expiresAt, kind, issuer, id, revokedAt);
        if (updated == 0) {
            // an event delivered late must not shorten a more recent revocation
            updated = this.jdbc.update(
                    "UPDATE " + this.table + " SET EXPIRES_AT = ? WHERE KIND = ? AND ISSUER = ? AND ID = ?", expiresAt,
                    kind, issuer, id);
        }
        return updated > 0;
    }

    @Override
    public boolean isSessionRevoked(String issuer, String sessionId) {
        return isRevoked(issuer, sessionId, null, null);
    }

    @Override
    public Instant getSubjectRevokedAt(String issuer, String subject) {
        if (issuer == null || subject == null) {
            return null;
        }
        Kept keptIssuer = Kept.of(issuer);
        Kept keptSubject = Kept.of(subject);
        List<Long> revokedAt = this.jdbc.query(
                "SELECT REVOKED_AT FROM " + this.table + " WHERE KIND = ? AND ISSUER = ? AND ID = ? AND EXPIRES_AT > ?",
                (row) -> row.getLong(1), kind(SUBJECT, keptIssuer, keptSubject), keptIssuer.text(), keptSubject.text(),
                this.clock.instant().toEpochMilli());
        return revokedAt.isEmpty() ? null : Instant.ofEpochMilli(revokedAt.get(0));
    }

    @Override
    public boolean isRevoked(String issuer, String sessionId, String subject, Instant issuedAt) {
        if (issuer == null || (sessionId == null && subject == null)) {
            return false;
        }
        List<String> conditions = new ArrayList<>();
        List<Object> arguments = new ArrayList<>();
        arguments.add(this.clock.instant().toEpochMilli());
        Kept keptIssuer = Kept.of(issuer);
        arguments.add(keptIssuer.text());
        if (sessionId != null) {
            Kept keptSession = Kept.of(sessionId);
            conditions.add("(KIND = ? AND ID = ?)");
            arguments.add(kind(SESSION, keptIssuer, keptSession));
            arguments.add(keptSession.text());
        }
        if (subject != null) {
            Kept keptSubject = Kept.of(subject);
            conditions.add("(KIND = ? AND ID = ?)");
            arguments.add(kind(SUBJECT, keptIssuer, keptSubject));
            arguments.add(keptSubject.text());
        }
        String query = "SELECT KIND, REVOKED_AT FROM " + this.table + " WHERE EXPIRES_AT > ? AND ISSUER = ? AND ("
                + String.join(" OR ", conditions) + ")";
        List<Boolean> revoked = this.jdbc.query(query, (row) -> row.getString(1).startsWith(SESSION) || issuedAt == null
                || issuedAt.toEpochMilli() <= row.getLong(2), arguments.toArray());
        return revoked.contains(Boolean.TRUE);
    }

    /**
     * The kind of a row, which also says what the row keeps as a SHA-256, see
     * {@link Kept}: {@code SESSION}, {@code SESSION/ID}, {@code SESSION/ISS} or
     * {@code SESSION/ISS+ID}. A row with text as it is and one with a SHA-256 are of
     * different kinds that way, so that no text is taken for the SHA-256 of another one,
     * whatever it looks like, and the rows of earlier releases, which kept all text as it
     * is, are found as before.
     */
    private static String kind(String kind, Kept issuer, Kept id) {
        if (issuer.hashed()) {
            return kind + (id.hashed() ? BOTH_HASHED : ISSUER_HASHED);
        }
        return id.hashed() ? kind + ID_HASHED : kind;
    }

    /**
     * What the table keeps for an issuer or an id: the text itself, or its SHA-256 where
     * a column cannot keep the text, as it is longer than {@value #MAX_LENGTH}
     * characters, holds U+0000, which PostgreSQL takes in no text column, or is not
     * Unicode, a surrogate without its pair. A revocation that could not be written would
     * not take effect, and its SET would be delivered again for good. Neither the id of a
     * session nor a subject has a length limit (OpenID Connect Core 1.0, section 2,
     * limits a {@code sub} to 255 ASCII characters, other identifiers of a subject are
     * not limited).
     *
     * @param text the text or the SHA-256 in hexadecimal digits
     * @param hashed whether it is the SHA-256
     */
    record Kept(
            String text,
            boolean hashed
    ) {

        static Kept of(String value) {
            if (value.length() <= MAX_LENGTH && value.indexOf('\0') < 0 && SsfUnicode.isWellFormed(value)) {
                return new Kept(value, false);
            }
            // the characters as they are, two bytes each: a charset would turn every
            // surrogate without its pair into the same replacement
            byte[] characters = new byte[value.length() * 2];
            for (int i = 0; i < value.length(); i++) {
                characters[2 * i] = (byte) (value.charAt(i) >>> 8);
                characters[2 * i + 1] = (byte) value.charAt(i);
            }
            try {
                return new Kept(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(characters)),
                        true);
            }
            catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException(ex);
            }
        }

    }

}
