package org.easyssf.transmitter.jdbc;

import java.time.Duration;
import java.time.InstantSource;
import java.util.List;

import org.easyssf.core.jdbc.SsfJdbcDuplicateKeyException;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.outbox.SsfOutboxLock;

/**
 * {@link SsfOutboxLock} as a row of a table: the lock the drainers of several nodes on
 * one database share. A lock is taken for a time; a node that dies with it leaves it to
 * the others when that time is over.
 *
 * <p>
 * The nodes compare the time of the lock with their own clocks, which have to agree
 * within a fraction of the lease.
 */
public class JdbcSsfOutboxLock implements SsfOutboxLock {

    private static final List<String> COLUMNS = List.of("NAME_KEY", "NAME", "HOLDER", "LOCKED_UNTIL");

    private final SsfJdbcOperations jdbc;

    private final SsfJdbcDialect dialect;

    private final String table;

    private final InstantSource clock;

    public JdbcSsfOutboxLock(SsfJdbcOperations jdbc) {
        this(jdbc, SsfJdbcDialect.of(jdbc.databaseProductName()), JdbcSsfTransmitterSchema.DEFAULT_TABLE_PREFIX,
                InstantSource.system());
    }

    /**
     * @param jdbc runs the SQL
     * @param dialect the SQL of the database
     * @param tablePrefix the prefix of the table names
     * @param clock tells the time, for a test that lets it pass
     */
    public JdbcSsfOutboxLock(SsfJdbcOperations jdbc, SsfJdbcDialect dialect, String tablePrefix, InstantSource clock) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.notNull(dialect, "dialect must not be null");
        SsfAssert.notNull(clock, "clock must not be null");
        this.jdbc = jdbc;
        this.dialect = dialect;
        this.table = JdbcSsfTransmitterSchema.outboxLockTable(tablePrefix);
        this.clock = clock;
    }

    @Override
    public boolean tryAcquire(String name, String holder, Duration lease) {
        SsfAssert.hasText(name, "name must not be empty");
        SsfAssert.hasText(holder, "holder must not be empty");
        SsfAssert.isTrue(lease != null && lease.isPositive(), "lease must be positive");
        long now = this.clock.instant().toEpochMilli();
        long until = now + lease.toMillis();
        String key = SsfJdbcKeys.of(name);
        // free, run out, or the holder's own: one statement, which only one node wins
        if (this.jdbc.update(
                "UPDATE " + this.table
                        + " SET HOLDER = ?, LOCKED_UNTIL = ? WHERE NAME_KEY = ? AND (HOLDER = ? OR LOCKED_UNTIL <= ?)",
                holder, until, key, holder, now) == 1) {
            return true;
        }
        // nobody ever had it
        try {
            return this.jdbc.update(this.dialect.insertIgnoringDuplicates(this.table, COLUMNS, List.of("NAME_KEY")),
                    key, name, holder, until) == 1;
        }
        catch (SsfJdbcDuplicateKeyException ex) {
            return false;
        }
    }

    @Override
    public void release(String name, String holder) {
        this.jdbc.update("UPDATE " + this.table + " SET LOCKED_UNTIL = 0 WHERE NAME_KEY = ? AND HOLDER = ?",
                SsfJdbcKeys.of(name), holder);
    }

}
