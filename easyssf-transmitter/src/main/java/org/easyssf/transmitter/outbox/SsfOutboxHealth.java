package org.easyssf.transmitter.outbox;

import java.time.Duration;
import java.util.Optional;

import org.easyssf.core.support.SsfAssert;

/**
 * Tells whether the outbox of a transmitter can be reached, for the health check of an
 * application: a transmitter whose outbox is a database queues and delivers nothing while
 * that database is away.
 *
 * <p>
 * The check looks one entry up by its identifier, which is cheap, and its answer is kept
 * for ten seconds by default: a health endpoint that is asked every second by a load
 * balancer and an orchestrator does not ask the database every time.
 */
public final class SsfOutboxHealth {

    /** the identifier that is looked up; no entry has it */
    private static final String PROBE = "health";

    private final SsfOutboxStore outbox;

    private final long maxAgeNanos;

    private volatile Checked last;

    public SsfOutboxHealth(SsfOutboxStore outbox) {
        this(outbox, Duration.ofSeconds(10));
    }

    /**
     * @param outbox the outbox of the transmitter
     * @param maxAge for how long an answer is given again without asking the outbox; zero
     * to ask every time
     */
    public SsfOutboxHealth(SsfOutboxStore outbox, Duration maxAge) {
        SsfAssert.notNull(outbox, "outbox must not be null");
        SsfAssert.isTrue(maxAge != null && !maxAge.isNegative(), "maxAge must not be negative");
        this.outbox = outbox;
        this.maxAgeNanos = maxAge.toNanos();
    }

    /**
     * @return why the outbox cannot be reached, empty if it can
     */
    public Optional<RuntimeException> failure() {
        Checked last = this.last;
        long now = System.nanoTime();
        if (last != null && now - last.at() < this.maxAgeNanos) {
            return Optional.ofNullable(last.failure());
        }
        RuntimeException failure = null;
        try {
            this.outbox.find(PROBE);
        }
        catch (RuntimeException ex) {
            failure = ex;
        }
        this.last = new Checked(failure, now);
        return Optional.ofNullable(failure);
    }

    private record Checked(
            RuntimeException failure,
            long at
    ) {
    }

}
