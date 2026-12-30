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
import org.easyssf.core.jdbc.SsfJdbcException;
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

    /** how often a revocation is tried when other instances change the same row */
    private static final int MAX_ATTEMPTS = 10;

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

    private final SsfReceiverJdbcStatements sql;

    /** how an identifier is written into a column of this database */
    private final JdbcSsfIdentifiers identifiers;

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
        this(jdbc, SsfReceiverJdbcStatements.of(tablePrefix), ttl);
    }

    /**
     * @param jdbc runs the SQL
     * @param statements the SQL, for an installation with statements of its own
     * @param ttl how long a revocation is kept, at least as long as the longest lifetime
     * of an access token
     */
    public JdbcSsfTokenRevocationStore(SsfJdbcOperations jdbc, SsfReceiverJdbcStatements statements, Duration ttl) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.notNull(statements, "statements must not be null");
        SsfAssert.isTrue(ttl != null && ttl.isPositive(), "ttl must be positive");
        this.jdbc = jdbc;
        this.sql = statements;
        this.identifiers = JdbcSsfIdentifiers.of(jdbc.databaseProductName());
        this.ttl = ttl;
        if (jdbc.tableExists(statements.revocationTable())) {
            // otherwise the first access reports the missing table
            JdbcSsfSchema.requireExactIdentifiers(jdbc, statements.revocationTable());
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
        return this.jdbc.update(this.sql.revocationDeleteExpired(), this.clock.instant().toEpochMilli());
    }

    private void revoke(String kind, String issuer, String id, Instant revokedAt) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.hasText(id, "id must not be empty");
        Kept keptIssuer = Kept.of(issuer);
        Kept keptId = Kept.of(id);
        kind = kind(kind, keptIssuer, keptId);
        issuer = this.identifiers.stored(keptIssuer.text());
        id = this.identifiers.stored(keptId.text());
        Instant now = this.clock.instant();
        purgeExpired();
        long expiresAt = now.plus(this.ttl).toEpochMilli();
        // Another instance may revoke the same session or subject at this moment, or
        // remove an expired row: a row that turns up between two of the statements, or
        // goes away, is seen by the next round, as each statement says what the row has
        // to be like for it to count
        long revoked = revokedAt.toEpochMilli();
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (update(kind, issuer, id, revoked, expiresAt) || isRecorded(kind, issuer, id, revoked, expiresAt)) {
                return;
            }
            try {
                this.jdbc.update(this.sql.revocationInsert(), kind, issuer, id, revoked, expiresAt);
                return;
            }
            catch (SsfJdbcDuplicateKeyException ex) {
                // revoked by another instance in between: the next round sees its row
            }
        }
        // not recorded: the handler fails and the SET is delivered again
        throw new SsfJdbcException(
                "The revocation could not be recorded, as other instances kept changing it; it is tried again "
                        + "when the SET is delivered again",
                null, null);
    }

    /**
     * Records the revocation in a row that is there.
     * @return whether a row was changed. {@code false} does not say that there is no row:
     * one that has the revocation already, or a more recent one that is kept for as long,
     * is not changed, see {@link #isRecorded}
     */
    private boolean update(String kind, String issuer, String id, long revokedAt, long expiresAt) {
        // an older revocation, or one of the same time, moves to this one, and is kept
        // for as long as the longer of the two
        if (this.jdbc.update(this.sql.revocationUpdate(), revokedAt, expiresAt, expiresAt, kind, issuer, id,
                revokedAt) > 0) {
            return true;
        }
        // an event delivered late does not shorten a more recent revocation, which is
        // only kept for longer, never for less long. The statement asks for a more recent
        // one: a row another instance wrote since the statement above may be an older
        // one, and this revocation would be lost if that row counted as recorded
        return this.jdbc.update(this.sql.revocationExtend(), expiresAt, kind, issuer, id, revokedAt, expiresAt) > 0;
    }

    /**
     * Whether the row there is has what was to be recorded: a revocation of this time or
     * a more recent one, kept for as long at least. That is the row neither update
     * changes, and also a row an update did set to what it has, with a driver that counts
     * the rows whose values changed and not the ones that matched.
     */
    private boolean isRecorded(String kind, String issuer, String id, long revokedAt, long expiresAt) {
        List<long[]> rows = this.jdbc.query(this.sql.revocationSelectRow(),
                (row) -> new long[] { row.getLong(1), row.getLong(2) }, kind, issuer, id);
        return !rows.isEmpty() && rows.getFirst()[0] >= revokedAt && rows.getFirst()[1] >= expiresAt;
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
        List<Long> revokedAt = this.jdbc.query(this.sql.revocationSelectRevokedAt(), (row) -> row.getLong(1),
                kind(SUBJECT, keptIssuer, keptSubject), this.identifiers.stored(keptIssuer.text()),
                this.identifiers.stored(keptSubject.text()), this.clock.instant().toEpochMilli());
        return revokedAt.isEmpty() ? null : Instant.ofEpochMilli(revokedAt.getFirst());
    }

    @Override
    public boolean isRevoked(String issuer, String sessionId, String subject, Instant issuedAt) {
        if (issuer == null || (sessionId == null && subject == null)) {
            return false;
        }
        int identifiers = 0;
        List<Object> arguments = new ArrayList<>();
        arguments.add(this.clock.instant().toEpochMilli());
        Kept keptIssuer = Kept.of(issuer);
        arguments.add(this.identifiers.stored(keptIssuer.text()));
        if (sessionId != null) {
            Kept keptSession = Kept.of(sessionId);
            identifiers++;
            arguments.add(kind(SESSION, keptIssuer, keptSession));
            arguments.add(this.identifiers.stored(keptSession.text()));
        }
        if (subject != null) {
            Kept keptSubject = Kept.of(subject);
            identifiers++;
            arguments.add(kind(SUBJECT, keptIssuer, keptSubject));
            arguments.add(this.identifiers.stored(keptSubject.text()));
        }
        String query = this.sql.revocationSelect(identifiers);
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
