package org.easyssf.receiver.jdbc;

/**
 * How the stores write the identifiers they keep (issuer, {@code jti}, the id of a
 * session or a subject) into a column: as they are, on every database but Microsoft SQL
 * Server.
 *
 * <p>
 * SQL Server compares text without its trailing spaces in every collation, a binary one
 * as well, so {@code "a"} and {@code "a "} would be one key: the second of two SETs whose
 * {@code jti} differ in that way would be taken for the first. There an identifier is
 * written with {@value #END} behind it. Two identifiers that differ in trailing spaces
 * then differ in front of the last character, which is compared. What is read back has it
 * taken off again. Together with the binary collation of the columns, see
 * {@link JdbcSsfSchema}, identifiers are compared exactly there too.
 */
final class JdbcSsfIdentifiers {

    /**
     * What ends an identifier in a column of Microsoft SQL Server.
     */
    static final String END = "|";

    private static final JdbcSsfIdentifiers AS_THEY_ARE = new JdbcSsfIdentifiers(false);

    private static final JdbcSsfIdentifiers ENDED = new JdbcSsfIdentifiers(true);

    private final boolean ended;

    private JdbcSsfIdentifiers(boolean ended) {
        this.ended = ended;
    }

    /**
     * @param databaseProductName the name of the database as its JDBC driver reports it,
     * may be {@code null}
     */
    static JdbcSsfIdentifiers of(String databaseProductName) {
        return JdbcSsfSchema.SQLSERVER.equalsIgnoreCase(databaseProductName) ? ENDED : AS_THEY_ARE;
    }

    /**
     * @param identifier an identifier as the receiver has it, may be {@code null}
     * @return what a column keeps for it and what it is looked up by
     */
    String stored(String identifier) {
        return (this.ended && identifier != null) ? identifier + END : identifier;
    }

    /**
     * @param stored what a column keeps, may be {@code null}
     * @return the identifier it is kept for
     */
    String read(String stored) {
        return (this.ended && stored != null && stored.endsWith(END))
                ? stored.substring(0, stored.length() - END.length()) : stored;
    }

}
