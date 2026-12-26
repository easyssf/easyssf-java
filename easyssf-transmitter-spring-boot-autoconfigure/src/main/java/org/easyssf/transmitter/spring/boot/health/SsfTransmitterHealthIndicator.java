package org.easyssf.transmitter.spring.boot.health;

import java.time.Duration;

import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.util.Assert;

/**
 * Health of the SSF transmitter: whether its outbox can be read. Without it nothing can
 * be queued or delivered, and the transmitter is {@code DOWN}.
 *
 * <p>
 * How many SETs wait or were given up is not health: an instance that is restarted for it
 * delivers them no better. That is what the metrics are for, see
 * {@code easyssf.transmitter.outbox.entries}.
 *
 * <p>
 * The check looks one entry up by its identifier, which is cheap, and its answer is kept
 * for ten seconds: a health endpoint that is asked every second by a load balancer and an
 * orchestrator does not ask the database every time.
 */
public class SsfTransmitterHealthIndicator implements HealthIndicator {

    /** the identifier that is looked up; no entry has it */
    private static final String PROBE = "health";

    private final SsfOutboxStore outbox;

    private final long maxAgeNanos;

    private volatile Checked last;

    public SsfTransmitterHealthIndicator(SsfOutboxStore outbox) {
        this(outbox, Duration.ofSeconds(10));
    }

    /**
     * @param outbox the outbox of the transmitter
     * @param maxAge for how long an answer is given again without asking the outbox; zero
     * to ask every time
     */
    public SsfTransmitterHealthIndicator(SsfOutboxStore outbox, Duration maxAge) {
        Assert.notNull(outbox, "outbox must not be null");
        Assert.isTrue(maxAge != null && !maxAge.isNegative(), "maxAge must not be negative");
        this.outbox = outbox;
        this.maxAgeNanos = maxAge.toNanos();
    }

    @Override
    public Health health() {
        Checked last = this.last;
        long now = System.nanoTime();
        if (last != null && now - last.at() < this.maxAgeNanos) {
            return last.health();
        }
        Health health = check();
        this.last = new Checked(health, now);
        return health;
    }

    private Health check() {
        try {
            this.outbox.find(PROBE);
            return Health.up().build();
        }
        catch (RuntimeException ex) {
            return Health.down(ex).build();
        }
    }

    private record Checked(
            Health health,
            long at
    ) {
    }

}
