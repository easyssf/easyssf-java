package org.easyssf.receiver.jdbc;

import java.util.Collections;

/**
 * The SQL of the stores of the receiver, a method for every statement, each with the
 * statement the stores run when nobody says otherwise. An installation that needs another
 * statement overrides its method: a hint for the optimizer, a table that is partitioned
 * or has columns of its own. The stores are given the statements, and the Spring Boot
 * starter takes a bean of this type.
 *
 * <p>
 * <b>What a statement has to keep.</b> The stores bind the parameters by position, in the
 * order the method names them, and read the rows of a query by position, in the order of
 * the columns the method names. An insert has to be refused for a row that is there, as
 * the stores tell a second delivery and a second instance by that. A statement that
 * changes rows names the state a row has to be in, in its {@code WHERE}: the stores go by
 * the number of rows that were changed to tell whether a claim still is theirs. Leave
 * those conditions in.
 *
 * <p>
 * The statements are the same for every database the stores are tested with. What creates
 * the tables, and what checks them, is {@link JdbcSsfSchema} and not part of this.
 */
public interface SsfReceiverJdbcStatements {

    /**
     * The state of a SET whose handlers are running.
     */
    String STATE_IN_PROGRESS = "IN_PROGRESS";

    /**
     * The state of a SET whose handlers are done.
     */
    String STATE_PROCESSED = "PROCESSED";

    /**
     * The statements of the library for a prefix of the table names.
     * @param tablePrefix the prefix of the table names
     */
    static SsfReceiverJdbcStatements of(String tablePrefix) {
        // refused here if it is not a name, and not with the first statement
        JdbcSsfSchema.processedSetTable(tablePrefix);
        return new SsfReceiverJdbcStatements() {

            @Override
            public String tablePrefix() {
                return tablePrefix;
            }

        };
    }

    /**
     * @return the prefix of the table names, {@code EASYSSF_} by default
     */
    default String tablePrefix() {
        return JdbcSsfSchema.DEFAULT_TABLE_PREFIX;
    }

    /**
     * @return the name of the table of the processed SETs
     */
    default String processedSetTable() {
        return JdbcSsfSchema.processedSetTable(tablePrefix());
    }

    /**
     * @return the name of the table of the acknowledgements of polled SETs
     */
    default String pollAckTable() {
        return JdbcSsfSchema.pollAckTable(tablePrefix());
    }

    /**
     * @return the name of the table of the revocations
     */
    default String revocationTable() {
        return JdbcSsfSchema.revocationTable(tablePrefix());
    }

    /**
     * @param count how many
     * @return that many placeholders, as in {@code ?, ?, ?}
     */
    static String placeholders(int count) {
        return String.join(", ", Collections.nCopies(count, "?"));
    }

    // ---- the processed sets

    /**
     * Claims a SET, or records one as processed; refused by the primary key when the SET
     * is there already, which is how a second delivery is told.
     *
     * <p>
     * Parameters: ISSUER, JTI, STATE, STATE_CHANGED_AT.
     */
    default String processedSetInsert() {
        return "INSERT INTO " + processedSetTable() + " (ISSUER, JTI, STATE, STATE_CHANGED_AT) VALUES (?, ?, ?, ?)";
    }

    /**
     * The state of a SET and since when it has it: two columns, {@code STATE} and
     * {@code STATE_CHANGED_AT}.
     *
     * <p>
     * Parameters: ISSUER, JTI.
     */
    default String processedSetSelect() {
        return "SELECT STATE, STATE_CHANGED_AT FROM " + processedSetTable() + " WHERE ISSUER = ? AND JTI = ?";
    }

    /**
     * Takes a claim over or renews it: both move the token of the claim, its {@code
     * STATE_CHANGED_AT}, forward, and only if it still is the one that is named.
     *
     * <p>
     * Parameters: the new STATE_CHANGED_AT, ISSUER, JTI, the STATE_CHANGED_AT until now.
     */
    default String processedSetMoveClaim() {
        return "UPDATE " + processedSetTable() + " SET STATE_CHANGED_AT = ? WHERE ISSUER = ? AND JTI = ? AND STATE = '"
                + STATE_IN_PROGRESS + "' AND STATE_CHANGED_AT = ?";
    }

    /**
     * Records that the handlers of a SET are done, if the claim still is the one that is
     * named.
     *
     * <p>
     * Parameters: the new STATE_CHANGED_AT, ISSUER, JTI, the STATE_CHANGED_AT of the
     * claim.
     */
    default String processedSetMarkProcessed() {
        return "UPDATE " + processedSetTable() + " SET STATE = '" + STATE_PROCESSED
                + "', STATE_CHANGED_AT = ? WHERE ISSUER = ? AND JTI = ? AND STATE = '" + STATE_IN_PROGRESS
                + "' AND STATE_CHANGED_AT = ?";
    }

    /**
     * Forgets a claim whose handlers failed, so that the SET is handled when it is
     * delivered again; only if the claim still is the one that is named.
     *
     * <p>
     * Parameters: ISSUER, JTI, the STATE_CHANGED_AT of the claim.
     */
    default String processedSetDelete() {
        return "DELETE FROM " + processedSetTable() + " WHERE ISSUER = ? AND JTI = ? AND STATE = '" + STATE_IN_PROGRESS
                + "' AND STATE_CHANGED_AT = ?";
    }

    /**
     * Removes what was kept for the retention time.
     *
     * <p>
     * Parameters: the STATE_CHANGED_AT they have to be older than.
     */
    default String processedSetDeleteExpired() {
        return "DELETE FROM " + processedSetTable() + " WHERE STATE_CHANGED_AT < ?";
    }

    // ---- the acknowledgements of polled sets

    /**
     * Notes a SET to acknowledge, or to report an error for, with the next poll request
     * (RFC 8936, section 2.4); refused by the primary key when it is noted already.
     *
     * <p>
     * Parameters: ISSUER, JTI, ERROR_CODE, ERROR_DESCRIPTION, RECORDED_AT.
     */
    default String pollAckInsert() {
        return "INSERT INTO " + pollAckTable()
                + " (ISSUER, JTI, ERROR_CODE, ERROR_DESCRIPTION, RECORDED_AT) VALUES (?, ?, ?, ?, ?)";
    }

    /**
     * What is to be acknowledged to a transmitter, the oldest first: three columns,
     * {@code JTI}, {@code ERROR_CODE} and {@code ERROR_DESCRIPTION}. The store limits the
     * rows through the JDBC driver, as the SQL for a limit differs between databases.
     *
     * <p>
     * Parameters: ISSUER.
     */
    default String pollAckSelect() {
        return "SELECT JTI, ERROR_CODE, ERROR_DESCRIPTION FROM " + pollAckTable()
                + " WHERE ISSUER = ? ORDER BY RECORDED_AT, JTI";
    }

    /**
     * Removes what a transmitter was told.
     *
     * <p>
     * Parameters: ISSUER, a JTI for each acknowledgement.
     */
    default String pollAckDelete(int jtis) {
        return "DELETE FROM " + pollAckTable() + " WHERE ISSUER = ? AND JTI IN (" + placeholders(jtis) + ")";
    }

    /**
     * How much waits to be acknowledged to a transmitter: one row, one number.
     *
     * <p>
     * Parameters: ISSUER.
     */
    default String pollAckCount() {
        return "SELECT COUNT(*) FROM " + pollAckTable() + " WHERE ISSUER = ?";
    }

    /**
     * Removes what was never acknowledged and was kept for the retention time.
     *
     * <p>
     * Parameters: the RECORDED_AT they have to be older than.
     */
    default String pollAckDeleteExpired() {
        return "DELETE FROM " + pollAckTable() + " WHERE RECORDED_AT < ?";
    }

    // ---- the revocations

    /**
     * Records that a session or the tokens of a subject are revoked; refused by the
     * primary key when there is a revocation already.
     *
     * <p>
     * Parameters: KIND, ISSUER, ID, REVOKED_AT, EXPIRES_AT.
     */
    default String revocationInsert() {
        return "INSERT INTO " + revocationTable()
                + " (KIND, ISSUER, ID, REVOKED_AT, EXPIRES_AT) VALUES (?, ?, ?, ?, ?)";
    }

    /**
     * Moves a revocation that is there to a later time; an event that was delivered late
     * changes no row and so does not shorten a more recent revocation. The revocation is
     * kept until the later of the two times it and the row have for that: an instance
     * that began before another one must not shorten what the other one wrote.
     *
     * <p>
     * Parameters: REVOKED_AT, EXPIRES_AT, EXPIRES_AT, KIND, ISSUER, ID, REVOKED_AT.
     */
    default String revocationUpdate() {
        return "UPDATE " + revocationTable()
                + " SET REVOKED_AT = ?, EXPIRES_AT = CASE WHEN EXPIRES_AT > ? THEN EXPIRES_AT ELSE ? END"
                + " WHERE KIND = ? AND ISSUER = ? AND ID = ? AND REVOKED_AT <= ?";
    }

    /**
     * Keeps a revocation that is more recent for longer, without changing since when it
     * counts, and never for less long than it is kept already. A row that is older, of
     * the same time, or kept for as long already is not changed. That no row changed
     * therefore does not say that there is none: the store asks with
     * {@link #revocationSelectRow()}.
     *
     * <p>
     * Parameters: EXPIRES_AT, KIND, ISSUER, ID, REVOKED_AT, EXPIRES_AT.
     */
    default String revocationExtend() {
        return "UPDATE " + revocationTable()
                + " SET EXPIRES_AT = ? WHERE KIND = ? AND ISSUER = ? AND ID = ? AND REVOKED_AT > ? AND EXPIRES_AT < ?";
    }

    /**
     * The revocation there is for a session or a subject, whether it still counts or not:
     * two columns, {@code REVOKED_AT} and {@code EXPIRES_AT}. For the store to tell, when
     * neither update changed a row, whether the row has what was to be recorded already,
     * a row that is the same included, which some drivers do not count as changed (MySQL
     * Connector/J with {@code useAffectedRows}).
     *
     * <p>
     * Parameters: KIND, ISSUER, ID.
     */
    default String revocationSelectRow() {
        return "SELECT REVOKED_AT, EXPIRES_AT FROM " + revocationTable() + " WHERE KIND = ? AND ISSUER = ? AND ID = ?";
    }

    /**
     * Since when the tokens of a subject are revoked: one column, {@code REVOKED_AT}.
     *
     * <p>
     * Parameters: KIND, ISSUER, ID, now.
     */
    default String revocationSelectRevokedAt() {
        return "SELECT REVOKED_AT FROM " + revocationTable()
                + " WHERE KIND = ? AND ISSUER = ? AND ID = ? AND EXPIRES_AT > ?";
    }

    /**
     * The revocations that count for a token, by its session, its subject or both: two
     * columns, {@code KIND} and {@code REVOKED_AT}. This runs for every request a
     * resource server checks.
     *
     * <p>
     * Parameters: now, ISSUER, then KIND and ID for each of the identifiers, one or two.
     */
    default String revocationSelect(int identifiers) {
        return "SELECT KIND, REVOKED_AT FROM " + revocationTable() + " WHERE EXPIRES_AT > ? AND ISSUER = ? AND ("
                + String.join(" OR ", Collections.nCopies(identifiers, "(KIND = ? AND ID = ?)")) + ")";
    }

    /**
     * Removes the revocations that no token can be affected by any more.
     *
     * <p>
     * Parameters: now.
     */
    default String revocationDeleteExpired() {
        return "DELETE FROM " + revocationTable() + " WHERE EXPIRES_AT <= ?";
    }

}
