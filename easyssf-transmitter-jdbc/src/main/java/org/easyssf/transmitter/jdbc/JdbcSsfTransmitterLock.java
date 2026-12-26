package org.easyssf.transmitter.jdbc;

import java.time.Duration;
import java.time.InstantSource;

import org.easyssf.core.jdbc.SsfJdbcDuplicateKeyException;
import org.easyssf.core.jdbc.SsfJdbcKeys;
import org.easyssf.core.jdbc.SsfJdbcOperations;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.lock.SsfTransmitterLock;

/**
 * {@link SsfTransmitterLock} as a row of a table: the lock the drainers of several nodes
 * on one database share. A lock is taken for a time; a node that dies with it leaves it
 * to the others when that time is over.
 *
 * <p>
 * The nodes compare the time of the lock with their own clocks, which have to agree
 * within a fraction of the lease.
 */
public class JdbcSsfTransmitterLock implements SsfTransmitterLock {

    private final SsfJdbcOperations jdbc;

    private final SsfTransmitterJdbcStatements sql;

    private final InstantSource clock;

    public JdbcSsfTransmitterLock(SsfJdbcOperations jdbc) {
        this(jdbc, SsfTransmitterJdbcStatements.of(jdbc), InstantSource.system());
    }

    /**
     * @param jdbc runs the SQL
     * @param dialect the SQL of the database
     * @param tablePrefix the prefix of the table names
     * @param clock tells the time, for a test that lets it pass
     */
    public JdbcSsfTransmitterLock(SsfJdbcOperations jdbc, SsfJdbcDialect dialect, String tablePrefix,
            InstantSource clock) {
        this(jdbc, statements(dialect, tablePrefix), clock);
    }

    /**
     * @param jdbc runs the SQL
     * @param statements the SQL, for an installation with statements of its own
     * @param clock tells the time, for a test that lets it pass
     */
    public JdbcSsfTransmitterLock(SsfJdbcOperations jdbc, SsfTransmitterJdbcStatements statements,
            InstantSource clock) {
        SsfAssert.notNull(jdbc, "jdbc must not be null");
        SsfAssert.notNull(statements, "statements must not be null");
        SsfAssert.notNull(clock, "clock must not be null");
        this.jdbc = jdbc;
        this.sql = statements;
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
        if (this.jdbc.update(this.sql.lockAcquire(), holder, until, key, holder, now) == 1) {
            return true;
        }
        // nobody ever had it
        try {
            return this.jdbc.update(this.sql.lockInsert(), key, name, holder, until) == 1;
        }
        catch (SsfJdbcDuplicateKeyException ex) {
            return false;
        }
    }

    @Override
    public void release(String name, String holder) {
        this.jdbc.update(this.sql.lockRelease(), SsfJdbcKeys.of(name), holder);
    }

    private static SsfTransmitterJdbcStatements statements(SsfJdbcDialect dialect, String tablePrefix) {
        SsfAssert.notNull(dialect, "dialect must not be null");
        return dialect.statements(tablePrefix);
    }

}
