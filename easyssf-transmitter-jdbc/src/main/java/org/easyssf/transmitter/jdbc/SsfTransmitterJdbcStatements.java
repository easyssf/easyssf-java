package org.easyssf.transmitter.jdbc;

import java.util.Collections;
import java.util.List;

import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.support.SsfAssert;

/**
 * The SQL of the stores of the transmitter, a method for every statement, each with the
 * statement the stores run when nobody says otherwise. An installation that needs another
 * statement overrides its method: a hint for the optimizer, another way to lock, a table
 * that is partitioned or has columns of its own. The stores are given the statements, and
 * the Spring Boot starter takes a bean of this type.
 *
 * <p>
 * <b>What a statement has to keep.</b> The stores bind the parameters by position, in the
 * order the method names them, and read the rows of a query by the names of the columns
 * the statement of the library selects. A statement that changes rows names the state a
 * row has to be in, in its {@code WHERE}: the stores go by the number of rows that were
 * changed to tell whether they won against another node. Leave those conditions in.
 *
 * <p>
 * <b>What differs between databases</b> is in the {@link #dialect()}: the insert that
 * does nothing for a row that is there, and the claim that passes over locked rows. The
 * statements of this type ask the dialect for those two; everything else is SQL every
 * database the library is tested with runs. A dialect in turn hands out its statements
 * ({@link SsfJdbcDialect#statements}), so that a dialect of an installation can bring
 * statements of its own.
 */
public interface SsfTransmitterJdbcStatements {

    /**
     * The columns of the outbox table, in the order {@link #outboxInsert()} sets them.
     */
    List<String> OUTBOX_COLUMNS = List.of("ID", "KIND", "ISSUER_KEY", "ISSUER", "OWNER_KEY", "OWNER_NAME", "CONTAINER",
            "DEDUP_KEY", "CORRELATION_ID", "ENTRY_TYPE", "STATUS", "PAYLOAD", "METADATA", "ATTEMPTS", "NEXT_ATTEMPT_AT",
            "LAST_ERROR", "DEAD_LETTER_CAUSE", "CREATED_AT", "SETTLED_AT", "CLAIM_TOKEN", "CLAIMED_UNTIL");

    /**
     * The start of every query for entries of the outbox, up to the name of the table:
     * the columns an entry is read from.
     */
    String OUTBOX_SELECT = "SELECT ID, KIND, ISSUER, OWNER_NAME, CONTAINER, CORRELATION_ID, ENTRY_TYPE,"
            + " STATUS, PAYLOAD, METADATA, ATTEMPTS, NEXT_ATTEMPT_AT, LAST_ERROR, DEAD_LETTER_CAUSE, CREATED_AT, SETTLED_AT,"
            + " CLAIM_TOKEN, CLAIMED_UNTIL FROM ";

    /**
     * The statuses of an entry that waits.
     */
    String OUTBOX_QUEUED = "('PENDING', 'HELD')";

    /**
     * The statuses of an entry that is settled.
     */
    String OUTBOX_TERMINAL = "('DELIVERED', 'DEAD_LETTER')";

    /**
     * What takes an entry from the tick that held it.
     */
    String OUTBOX_UNCLAIMED = "CLAIM_TOKEN = NULL, CLAIMED_UNTIL = NULL";

    /**
     * What makes an entry one that waited too long and that no tick holds.
     */
    String OUTBOX_EXPIRED = " AND STATUS IN " + OUTBOX_QUEUED
            + " AND CREATED_AT < ? AND (CLAIM_TOKEN IS NULL OR CLAIMED_UNTIL <= ?)";

    /**
     * The columns of the stream table, in the order {@link #streamInsert()} sets them.
     */
    List<String> STREAM_COLUMNS = List.of("ISSUER_KEY", "STREAM_ID", "ISSUER", "RECEIVER_KEY", "RECEIVER", "STATUS",
            "STATUS_REASON", "CONFIGURATION", "REQUEST", "ATTRIBUTES", "CREATED_AT", "UPDATED_AT", "LAST_ACTIVITY_AT",
            "GENERATION");

    /**
     * The start of every query for streams, up to the name of the table: the columns a
     * stream is read from.
     */
    String STREAM_SELECT = "SELECT STREAM_ID, RECEIVER, STATUS, STATUS_REASON, CONFIGURATION, REQUEST,"
            + " ATTRIBUTES, CREATED_AT, UPDATED_AT, LAST_ACTIVITY_AT, GENERATION FROM ";

    /**
     * The columns of the table of the subjects, in the order {@link #subjectInsert()}
     * sets them.
     */
    List<String> SUBJECT_COLUMNS = List.of("ISSUER_KEY", "SUBJECT_KEY", "STREAM_ID", "KIND", "SUBJECT");

    /**
     * The columns of the receiver table, in the order {@link #receiverInsert()} sets
     * them.
     */
    List<String> RECEIVER_COLUMNS = List.of("ISSUER_KEY", "NAME_KEY", "ISSUER", "NAME", "CLIENT_KEY", "REGISTRATION");

    /**
     * The columns of the lock table, in the order {@link #lockInsert()} sets them.
     */
    List<String> LOCK_COLUMNS = List.of("NAME_KEY", "NAME", "HOLDER", "LOCKED_UNTIL");

    /**
     * The statements for a database, on tables with the default names.
     * @param jdbc tells which database it is
     */
    static SsfTransmitterJdbcStatements of(SsfJdbcOperations jdbc) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        return SsfJdbcDialect.of(jdbc.databaseProductName()).statements(JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX);
    }

    /**
     * The statements of the library for a dialect and a prefix of the table names. What a
     * dialect hands out is asked of the dialect, {@link SsfJdbcDialect#statements}.
     * @param dialect the SQL that differs between databases
     * @param tablePrefix the prefix of the table names
     */
    static SsfTransmitterJdbcStatements of(SsfJdbcDialect dialect, String tablePrefix) {
        SsfAssert.notNull(dialect, "dialect must not be null");
        // refused here if it is not a name, and not with the first statement
        JdbcSsfTransmitterSchema.outboxTable(tablePrefix);
        return new SsfTransmitterJdbcStatements() {

            @Override
            public SsfJdbcDialect dialect() {
                return dialect;
            }

            @Override
            public String tablePrefix() {
                return tablePrefix;
            }

        };
    }

    /**
     * @return the SQL that differs between databases; the plain one by default
     */
    default SsfJdbcDialect dialect() {
        return SsfJdbcDialect.STANDARD;
    }

    /**
     * @return the prefix of the table names, {@code EASYSSF_} by default
     */
    default String tablePrefix() {
        return JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX;
    }

    /**
     * @return the name of the outbox table
     */
    default String outboxTable() {
        return JdbcSsfTransmitterSchema.outboxTable(tablePrefix());
    }

    /**
     * @return the name of the stream table
     */
    default String streamTable() {
        return JdbcSsfTransmitterSchema.streamTable(tablePrefix());
    }

    /**
     * @return the name of the table of the subjects of the streams
     */
    default String streamSubjectTable() {
        return JdbcSsfTransmitterSchema.streamSubjectTable(tablePrefix());
    }

    /**
     * @return the name of the receiver table
     */
    default String receiverTable() {
        return JdbcSsfTransmitterSchema.receiverTable(tablePrefix());
    }

    /**
     * @return the name of the lock table
     */
    default String lockTable() {
        return JdbcSsfTransmitterSchema.lockTable(tablePrefix());
    }

    /**
     * An update that settles an entry the tick still holds: the changes, and that no tick
     * holds it any more. The four statements that record what became of an entry are made
     * of it.
     * @param changes what is set, as in {@code STATUS = 'DELIVERED', SETTLED_AT = ?}
     * @return the statement; its last parameters are ID and CLAIM_TOKEN
     */
    default String outboxSettle(String changes) {
        return "UPDATE " + outboxTable() + " SET " + changes + ", " + OUTBOX_UNCLAIMED
                + " WHERE ID = ? AND CLAIM_TOKEN = ? AND STATUS = 'PENDING'";
    }

    /**
     * @param count how many
     * @return that many placeholders, as in {@code ?, ?, ?}
     */
    static String placeholders(int count) {
        return String.join(", ", Collections.nCopies(count, "?"));
    }

    /**
     * The table of the outbox in a query that looks through it for the entries of a kind,
     * a stream or a status: the table, and what the dialect has a query pass over locked
     * rows with ({@link SsfJdbcDialect#passingOverLockedRows()}). A SET that was queued
     * in a transaction that is still open is such a row, and it is none of the entries
     * that wait until that transaction ends.
     *
     * <p>
     * Not for a query that has to see every entry there is: the one that says whether a
     * stream has an older entry or one under way ({@link #outboxSelectHeads}) waits for a
     * row another statement is changing, as passing over it would take a stream for free
     * while its entry is being claimed.
     */
    default String outboxRead() {
        return outboxTable() + dialect().passingOverLockedRows();
    }

    // ---- the outbox

    /**
     * Queues an entry; does nothing, or is refused by the unique key, when the owner has
     * an entry with that correlation identifier already.
     *
     * <p>
     * Parameters: the columns of {@link #OUTBOX_COLUMNS} in their order.
     */
    default String outboxInsert() {
        return dialect().insertIgnoringDuplicates(outboxTable(), OUTBOX_COLUMNS, List.of("DEDUP_KEY"));
    }

    /**
     * One entry.
     *
     * <p>
     * Parameters: ID.
     */
    default String outboxSelectById() {
        return OUTBOX_SELECT + outboxTable() + " WHERE ID = ?";
    }

    /**
     * The entry of an owner for a correlation identifier.
     *
     * <p>
     * Parameters: DEDUP_KEY.
     */
    default String outboxSelectByDedupKey() {
        return OUTBOX_SELECT + outboxTable() + " WHERE DEDUP_KEY = ?";
    }

    /**
     * The owners another tick is delivering to: one column, {@code OWNER_KEY}.
     *
     * <p>
     * Parameters: KIND, the token of the tick that asks, now.
     */
    default String outboxSelectBusyOwners() {
        return "SELECT DISTINCT OWNER_KEY FROM " + outboxRead()
        // only an entry that waits is claimed, and every statement that changes the
        // status takes the claim away: saying so lets the database look at the
        // entries that wait alone, and not at every delivered one of the kind
                + " WHERE KIND = ? AND STATUS = 'PENDING' AND CLAIM_TOKEN IS NOT NULL AND CLAIM_TOKEN <> ?"
                + " AND CLAIMED_UNTIL > ?";
    }

    /**
     * The entries that are due and not claimed, the oldest first.
     *
     * <p>
     * Parameters: KIND, now, now, and ISSUER_KEY if for an issuer.
     */
    default String outboxSelectDue(boolean forIssuer) {
        return OUTBOX_SELECT + outboxRead() + " WHERE KIND = ? AND STATUS = 'PENDING' AND NEXT_ATTEMPT_AT <= ?"
                + " AND (CLAIM_TOKEN IS NULL OR CLAIMED_UNTIL <= ?)" + (forIssuer ? " AND ISSUER_KEY = ?" : "")
                + " ORDER BY CREATED_AT, ID";
    }

    /**
     * Takes one entry for a tick if it is still pending, unclaimed, due and of the kind
     * the tick delivers; of two that try, one changes a row. The entry was read before
     * and may be another by now. It may have gone the way of its stream: a tick that
     * pushes would hold an entry that is to be fetched, which nothing moves while it is
     * held. And another node may have pushed it, failed and put it off: it would be
     * pushed again at once, whatever the backoff or the receiver's {@code Retry-After}
     * says, and an attempt counted early.
     *
     * <p>
     * Parameters: CLAIM_TOKEN, CLAIMED_UNTIL, ID, KIND, now, now.
     */
    default String outboxClaim() {
        return "UPDATE " + outboxTable() + " SET CLAIM_TOKEN = ?, CLAIMED_UNTIL = ? WHERE ID = ? AND KIND = ?"
                + " AND STATUS = 'PENDING' AND NEXT_ATTEMPT_AT <= ?"
                + " AND (CLAIM_TOKEN IS NULL OR CLAIMED_UNTIL <= ?)";
    }

    /**
     * The identifiers of the oldest due entry of each owner that has nothing under way,
     * for drainers that work at the same time: one column, {@code ID}, of the table under
     * the alias {@code o}.
     *
     * <p>
     * Parameters: KIND, now, now, ISSUER_KEY if for an issuer, an OWNER_KEY for each
     * excluded owner, now, now.
     */
    default String outboxSelectHeads(boolean forIssuer, int excludedOwners) {
        return "SELECT o.ID FROM " + outboxTable()
                + " o WHERE o.KIND = ? AND o.STATUS = 'PENDING' AND o.NEXT_ATTEMPT_AT <= ?"
                + " AND (o.CLAIM_TOKEN IS NULL OR o.CLAIMED_UNTIL <= ?)" + (forIssuer ? " AND o.ISSUER_KEY = ?" : "")
                + ((excludedOwners > 0) ? " AND o.OWNER_KEY NOT IN (" + placeholders(excludedOwners) + ")" : "")
                // nothing of an owner that has an entry under way, and of the others the
                // oldest due entry only: no older one that is due as well
                + " AND NOT EXISTS (SELECT 1 FROM " + outboxTable() + " b WHERE b.KIND = o.KIND"
                + " AND b.OWNER_KEY = o.OWNER_KEY AND b.STATUS = 'PENDING' AND ((b.CLAIM_TOKEN IS NOT NULL"
                + " AND b.CLAIMED_UNTIL > ?) OR (b.NEXT_ATTEMPT_AT <= ? AND (b.CREATED_AT < o.CREATED_AT"
                + " OR (b.CREATED_AT = o.CREATED_AT AND b.ID < o.ID))))) ORDER BY o.CREATED_AT, o.ID";
    }

    /**
     * Takes the entries of {@link #outboxSelectHeads} in one statement that passes over
     * rows another claim is taking. {@code null}, which is what a database without such a
     * statement answers, makes the store read the candidates and take them one by one
     * with {@link #outboxClaim()}.
     *
     * <p>
     * Parameters: CLAIM_TOKEN, CLAIMED_UNTIL, then those of {@link #outboxSelectHeads}.
     */
    default String outboxClaimHeads(boolean forIssuer, int excludedOwners, int limit) {
        return dialect().claimSkippingLocked(outboxTable(), outboxSelectHeads(forIssuer, excludedOwners), limit);
    }

    /**
     * What one claim of a tick took, the oldest first.
     *
     * <p>
     * Parameters: KIND, CLAIM_TOKEN, CLAIMED_UNTIL.
     */
    default String outboxSelectClaimedBy() {
        return OUTBOX_SELECT + outboxTable() + " WHERE KIND = ? AND CLAIM_TOKEN = ? AND CLAIMED_UNTIL = ?"
                + " AND STATUS = 'PENDING' ORDER BY CREATED_AT, ID";
    }

    /**
     * One entry if a tick still holds it.
     *
     * <p>
     * Parameters: ID, CLAIM_TOKEN.
     */
    default String outboxSelectClaimed() {
        return OUTBOX_SELECT + outboxTable() + " WHERE ID = ? AND CLAIM_TOKEN = ? AND STATUS = 'PENDING'";
    }

    /**
     * Records a delivery for an entry the tick still holds.
     *
     * <p>
     * Parameters: SETTLED_AT, ID, CLAIM_TOKEN.
     */
    default String outboxMarkDelivered() {
        return outboxSettle("STATUS = 'DELIVERED', ATTEMPTS = ATTEMPTS + 1, SETTLED_AT = ?, LAST_ERROR = NULL");
    }

    /**
     * Records a failed attempt and when the next one is due.
     *
     * <p>
     * Parameters: NEXT_ATTEMPT_AT, LAST_ERROR, ID, CLAIM_TOKEN.
     */
    default String outboxRecordFailure() {
        return outboxSettle("ATTEMPTS = ATTEMPTS + 1, NEXT_ATTEMPT_AT = ?, LAST_ERROR = ?");
    }

    /**
     * Puts an entry off without counting an attempt.
     *
     * <p>
     * Parameters: NEXT_ATTEMPT_AT, LAST_ERROR, ID, CLAIM_TOKEN.
     */
    default String outboxDefer() {
        return outboxSettle("NEXT_ATTEMPT_AT = ?, LAST_ERROR = ?");
    }

    /**
     * Gives an entry up.
     *
     * <p>
     * Parameters: what to add to ATTEMPTS (1 or 0), LAST_ERROR, DEAD_LETTER_CAUSE,
     * SETTLED_AT, ID, CLAIM_TOKEN.
     */
    default String outboxMarkDeadLetter() {
        return outboxSettle(
                "STATUS = 'DEAD_LETTER', ATTEMPTS = ATTEMPTS + ?, LAST_ERROR = ?, DEAD_LETTER_CAUSE = ?, SETTLED_AT = ?");
    }

    /**
     * Gives an entry back that a tick took and did not get to.
     *
     * <p>
     * Parameters: ID, CLAIM_TOKEN.
     */
    default String outboxReleaseClaim() {
        return "UPDATE " + outboxTable() + " SET " + OUTBOX_UNCLAIMED + " WHERE ID = ? AND CLAIM_TOKEN = ?";
    }

    /**
     * Holds what waits for an owner and no tick holds: its stream was paused.
     *
     * <p>
     * Parameters: KIND, OWNER_KEY, now, an ENTRY_TYPE for each type that is left as it
     * is.
     * @param exceptTypes how many types are left as they are
     */
    default String outboxHold(int exceptTypes) {
        return "UPDATE " + outboxTable() + " SET STATUS = 'HELD', " + OUTBOX_UNCLAIMED
                + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS = 'PENDING'"
                + " AND (CLAIM_TOKEN IS NULL OR CLAIMED_UNTIL <= ?)" + outboxExceptTypes(exceptTypes);
    }

    /**
     * The end of a statement that leaves entries of some types alone; nothing for no
     * type. An entry without a type is none of them.
     * @param exceptTypes how many types
     */
    default String outboxExceptTypes(int exceptTypes) {
        return (exceptTypes > 0) ? " AND (ENTRY_TYPE IS NULL OR ENTRY_TYPE NOT IN (" + placeholders(exceptTypes) + "))"
                : "";
    }

    /**
     * Makes what was held for an owner due.
     *
     * <p>
     * Parameters: NEXT_ATTEMPT_AT, KIND, OWNER_KEY.
     */
    default String outboxRelease() {
        return "UPDATE " + outboxTable() + " SET STATUS = 'PENDING', NEXT_ATTEMPT_AT = ?"
                + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS = 'HELD'";
    }

    /**
     * Drops what waits or is held for an owner.
     *
     * <p>
     * Parameters: KIND, OWNER_KEY, an ENTRY_TYPE for each type that is left as it is.
     * @param exceptTypes how many types are left as they are
     */
    default String outboxDiscardQueued(int exceptTypes) {
        return "DELETE FROM " + outboxTable() + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS IN " + OUTBOX_QUEUED
                + outboxExceptTypes(exceptTypes);
    }

    /**
     * Moves what waits for an owner and no tick holds to another kind: its stream is
     * pushed to where it was polled, or the other way round.
     *
     * <p>
     * Parameters: the new KIND, the KIND until now, OWNER_KEY, now.
     */
    default String outboxChangeKind() {
        return outboxHandOver() + " AND (CLAIM_TOKEN IS NULL OR CLAIMED_UNTIL <= ?)";
    }

    /**
     * Moves what waits for an owner to another kind, what a tick holds included, which is
     * no tick's afterwards.
     *
     * <p>
     * Parameters: the new KIND, the KIND until now, OWNER_KEY.
     */
    default String outboxHandOver() {
        return "UPDATE " + outboxTable() + " SET KIND = ?, " + OUTBOX_UNCLAIMED
                + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS IN " + OUTBOX_QUEUED;
    }

    /**
     * What waits for an owner, the oldest first: what a poll request is answered with.
     *
     * <p>
     * Parameters: KIND, OWNER_KEY.
     */
    default String outboxSelectPending() {
        return OUTBOX_SELECT + outboxRead()
                + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS = 'PENDING' ORDER BY CREATED_AT, ID";
    }

    /**
     * How many entries of an owner have a status: one row, one number.
     *
     * <p>
     * Parameters: KIND, OWNER_KEY, STATUS.
     */
    default String outboxCount() {
        return "SELECT COUNT(*) FROM " + outboxRead() + " WHERE KIND = ? AND OWNER_KEY = ? AND STATUS = ?";
    }

    /**
     * Records that a receiver acknowledged an entry in a poll request (RFC 8936, section
     * 2.4).
     *
     * <p>
     * Parameters: SETTLED_AT, DEDUP_KEY, KIND.
     */
    default String outboxAcknowledge() {
        return "UPDATE " + outboxTable() + " SET STATUS = 'DELIVERED', SETTLED_AT = ?, LAST_ERROR = NULL, "
                + OUTBOX_UNCLAIMED + " WHERE DEDUP_KEY = ? AND KIND = ? AND STATUS = 'PENDING'";
    }

    /**
     * Gives an entry up that a receiver reported an error for in a poll request.
     *
     * <p>
     * Parameters: LAST_ERROR, SETTLED_AT, DEDUP_KEY, KIND.
     */
    default String outboxReject() {
        return "UPDATE " + outboxTable() + " SET STATUS = 'DEAD_LETTER', LAST_ERROR = ?, SETTLED_AT = ?,"
                + " DEAD_LETTER_CAUSE = 'RECEIVER_ERROR', " + OUTBOX_UNCLAIMED
                + " WHERE DEDUP_KEY = ? AND KIND = ? AND STATUS = 'PENDING'";
    }

    /**
     * The identifiers of the entries that waited too long, the oldest first: one column,
     * {@code ID}.
     *
     * <p>
     * Parameters: KIND, the CREATED_AT they have to be older than, now, and ISSUER_KEY if
     * for an issuer.
     */
    default String outboxSelectExpired(boolean forIssuer) {
        return "SELECT ID FROM " + outboxRead() + " WHERE KIND = ?" + OUTBOX_EXPIRED
                + (forIssuer ? " AND ISSUER_KEY = ?" : "") + " ORDER BY CREATED_AT, ID";
    }

    /**
     * Gives one entry up that waited too long, if it still does.
     *
     * <p>
     * Parameters: LAST_ERROR, SETTLED_AT, ID, the CREATED_AT it has to be older than,
     * now.
     */
    default String outboxExpire() {
        return "UPDATE " + outboxTable() + " SET STATUS = 'DEAD_LETTER', LAST_ERROR = ?, SETTLED_AT = ?,"
                + " DEAD_LETTER_CAUSE = 'PENDING_MAX_AGE', " + OUTBOX_UNCLAIMED + " WHERE ID = ?" + OUTBOX_EXPIRED;
    }

    /**
     * Removes settled entries that were kept long enough, counted from when they were
     * settled: delivered, or given up.
     *
     * <p>
     * Parameters: KIND, STATUS, the SETTLED_AT they have to be older than, and ISSUER_KEY
     * if for an issuer.
     */
    default String outboxPurge(boolean forIssuer) {
        return "DELETE FROM " + outboxTable() + " WHERE KIND = ? AND STATUS = ? AND SETTLED_AT < ?"
                + (forIssuer ? " AND ISSUER_KEY = ?" : "");
    }

    /**
     * Queues a settled entry anew, with all its attempts.
     *
     * <p>
     * Parameters: CREATED_AT, NEXT_ATTEMPT_AT, ID, KIND.
     */
    default String outboxRequeue() {
        return "UPDATE " + outboxTable() + " SET STATUS = 'PENDING', ATTEMPTS = 0, CREATED_AT = ?, NEXT_ATTEMPT_AT = ?,"
                + " SETTLED_AT = NULL, LAST_ERROR = NULL, DEAD_LETTER_CAUSE = NULL, " + OUTBOX_UNCLAIMED
                + " WHERE ID = ? AND KIND = ?" + " AND STATUS IN " + OUTBOX_TERMINAL;
    }

    /**
     * The entries with a status, the oldest first: what an operator looks at.
     *
     * <p>
     * Parameters: KIND, STATUS, and ISSUER_KEY if for an issuer.
     */
    default String outboxSelectByStatus(boolean forIssuer) {
        return OUTBOX_SELECT + outboxRead() + " WHERE KIND = ? AND STATUS = ?"
                + (forIssuer ? " AND ISSUER_KEY = ?" : "") + " ORDER BY CREATED_AT, ID";
    }

    /**
     * Removes one entry.
     *
     * <p>
     * Parameters: ID, KIND.
     */
    default String outboxDelete() {
        return "DELETE FROM " + outboxTable() + " WHERE ID = ? AND KIND = ?";
    }

    /**
     * How many entries have which status: a row for each status, {@code STATUS} and a
     * number.
     *
     * <p>
     * Parameters: KIND, and ISSUER_KEY if for an issuer.
     */
    default String outboxCountByStatus(boolean forIssuer) {
        return "SELECT STATUS, COUNT(*) FROM " + outboxRead() + " WHERE KIND = ?"
                + (forIssuer ? " AND ISSUER_KEY = ?" : "") + " GROUP BY STATUS";
    }

    // ---- the streams

    /**
     * One stream.
     *
     * <p>
     * Parameters: ISSUER_KEY, STREAM_ID.
     */
    default String streamSelect() {
        return STREAM_SELECT + streamTable() + " WHERE ISSUER_KEY = ? AND STREAM_ID = ?";
    }

    /**
     * The streams of a receiver, the oldest first.
     *
     * <p>
     * Parameters: ISSUER_KEY, RECEIVER_KEY.
     */
    default String streamSelectByReceiver() {
        return STREAM_SELECT + streamTable()
                + " WHERE ISSUER_KEY = ? AND RECEIVER_KEY = ? ORDER BY CREATED_AT, STREAM_ID";
    }

    /**
     * The streams of a transmitter, the oldest first.
     *
     * <p>
     * Parameters: ISSUER_KEY.
     */
    default String streamSelectAll() {
        return STREAM_SELECT + streamTable() + " WHERE ISSUER_KEY = ? ORDER BY CREATED_AT, STREAM_ID";
    }

    /**
     * Stores a new stream; does nothing, or is refused by the primary key, when it is
     * there already.
     *
     * <p>
     * Parameters: the columns of {@link #STREAM_COLUMNS} in their order.
     */
    default String streamInsert() {
        return dialect().insertIgnoringDuplicates(streamTable(), STREAM_COLUMNS, List.of("ISSUER_KEY", "STREAM_ID"));
    }

    /**
     * Stores a stream that is there. When its receiver was last seen is not part of it,
     * see {@link #streamTouch()}.
     *
     * <p>
     * Parameters: RECEIVER_KEY, RECEIVER, STATUS, STATUS_REASON, CONFIGURATION, REQUEST,
     * ATTRIBUTES, CREATED_AT, UPDATED_AT, GENERATION, ISSUER_KEY, STREAM_ID.
     */
    default String streamUpdate() {
        return "UPDATE " + streamTable() + " SET RECEIVER_KEY = ?, RECEIVER = ?, STATUS = ?, STATUS_REASON = ?,"
                + " CONFIGURATION = ?, REQUEST = ?, ATTRIBUTES = ?, CREATED_AT = ?, UPDATED_AT = ?, GENERATION = ?"
                + " WHERE ISSUER_KEY = ? AND STREAM_ID = ?";
    }

    /**
     * Notes when the receiver of a stream was last seen (SSF 1.0, section 8.1.1).
     *
     * <p>
     * Parameters: LAST_ACTIVITY_AT, ISSUER_KEY, STREAM_ID.
     */
    default String streamTouch() {
        return "UPDATE " + streamTable() + " SET LAST_ACTIVITY_AT = ? WHERE ISSUER_KEY = ? AND STREAM_ID = ?";
    }

    /**
     * Removes a stream.
     *
     * <p>
     * Parameters: ISSUER_KEY, STREAM_ID.
     */
    default String streamDelete() {
        return "DELETE FROM " + streamTable() + " WHERE ISSUER_KEY = ? AND STREAM_ID = ?";
    }

    // ---- the subjects of the streams

    /**
     * Stores that a stream follows or leaves out a subject; does nothing, or is refused
     * by the primary key, when the stream has the subject already.
     *
     * <p>
     * Parameters: the columns of {@link #SUBJECT_COLUMNS} in their order.
     */
    default String subjectInsert() {
        return dialect().insertIgnoringDuplicates(streamSubjectTable(), SUBJECT_COLUMNS,
                List.of("ISSUER_KEY", "SUBJECT_KEY", "STREAM_ID"));
    }

    /**
     * Changes whether a stream follows or leaves out a subject it has.
     *
     * <p>
     * Parameters: KIND, ISSUER_KEY, SUBJECT_KEY, STREAM_ID.
     */
    default String subjectUpdateKind() {
        return "UPDATE " + streamSubjectTable()
                + " SET KIND = ? WHERE ISSUER_KEY = ? AND SUBJECT_KEY = ? AND STREAM_ID = ?";
    }

    /**
     * Removes a subject from a stream.
     *
     * <p>
     * Parameters: ISSUER_KEY, SUBJECT_KEY, STREAM_ID.
     */
    default String subjectDelete() {
        return "DELETE FROM " + streamSubjectTable() + " WHERE ISSUER_KEY = ? AND SUBJECT_KEY = ? AND STREAM_ID = ?";
    }

    /**
     * The streams that follow, or leave out, one of some subjects: one column, {@code
     * STREAM_ID}.
     *
     * <p>
     * Parameters: ISSUER_KEY, KIND, a SUBJECT_KEY for each subject.
     */
    default String subjectSelectStreams(int subjects) {
        return "SELECT DISTINCT STREAM_ID FROM " + streamSubjectTable() + " WHERE ISSUER_KEY = ? AND KIND = ?"
                + " AND SUBJECT_KEY IN (" + placeholders(subjects) + ")";
    }

    /**
     * Removes all subjects of a stream.
     *
     * <p>
     * Parameters: ISSUER_KEY, STREAM_ID.
     */
    default String subjectDeleteOfStream() {
        return "DELETE FROM " + streamSubjectTable() + " WHERE ISSUER_KEY = ? AND STREAM_ID = ?";
    }

    // ---- the receivers

    /**
     * One receiver by its name: one column, {@code REGISTRATION}.
     *
     * <p>
     * Parameters: ISSUER_KEY, NAME_KEY.
     */
    default String receiverSelectByName() {
        return "SELECT REGISTRATION FROM " + receiverTable() + " WHERE ISSUER_KEY = ? AND NAME_KEY = ?";
    }

    /**
     * The receiver an OAuth 2.0 client is: one column, {@code REGISTRATION}.
     *
     * <p>
     * Parameters: ISSUER_KEY, CLIENT_KEY.
     */
    default String receiverSelectByClient() {
        return "SELECT REGISTRATION FROM " + receiverTable() + " WHERE ISSUER_KEY = ? AND CLIENT_KEY = ?";
    }

    /**
     * The receivers of a transmitter by name: one column, {@code REGISTRATION}.
     *
     * <p>
     * Parameters: ISSUER_KEY.
     */
    default String receiverSelectAll() {
        return "SELECT REGISTRATION FROM " + receiverTable() + " WHERE ISSUER_KEY = ? ORDER BY NAME";
    }

    /**
     * Stores a receiver that is there.
     *
     * <p>
     * Parameters: CLIENT_KEY, REGISTRATION, ISSUER_KEY, NAME_KEY.
     */
    default String receiverUpdate() {
        return "UPDATE " + receiverTable()
                + " SET CLIENT_KEY = ?, REGISTRATION = ? WHERE ISSUER_KEY = ? AND NAME_KEY = ?";
    }

    /**
     * Stores a new receiver; does nothing, or is refused by the primary key, when it is
     * there already. A client that is another receiver already is refused by the unique
     * key.
     *
     * <p>
     * Parameters: the columns of {@link #RECEIVER_COLUMNS} in their order.
     */
    default String receiverInsert() {
        return dialect().insertIgnoringDuplicates(receiverTable(), RECEIVER_COLUMNS, List.of("ISSUER_KEY", "NAME_KEY"));
    }

    /**
     * Removes a receiver.
     *
     * <p>
     * Parameters: ISSUER_KEY, NAME_KEY.
     */
    default String receiverDelete() {
        return "DELETE FROM " + receiverTable() + " WHERE ISSUER_KEY = ? AND NAME_KEY = ?";
    }

    // ---- the lock

    /**
     * Takes a lock that is free, has run out, or is the holder's own; of two nodes that
     * try, one changes the row.
     *
     * <p>
     * Parameters: HOLDER, LOCKED_UNTIL, NAME_KEY, HOLDER, now.
     */
    default String lockAcquire() {
        return "UPDATE " + lockTable()
                + " SET HOLDER = ?, LOCKED_UNTIL = ? WHERE NAME_KEY = ? AND (HOLDER = ? OR LOCKED_UNTIL <= ?)";
    }

    /**
     * Takes a lock nobody ever had; does nothing, or is refused by the primary key, when
     * another node was faster.
     *
     * <p>
     * Parameters: the columns of {@link #LOCK_COLUMNS} in their order.
     */
    default String lockInsert() {
        return dialect().insertIgnoringDuplicates(lockTable(), LOCK_COLUMNS, List.of("NAME_KEY"));
    }

    /**
     * Gives a lock back.
     *
     * <p>
     * Parameters: NAME_KEY, HOLDER.
     */
    default String lockRelease() {
        return "UPDATE " + lockTable() + " SET LOCKED_UNTIL = 0 WHERE NAME_KEY = ? AND HOLDER = ?";
    }

}
