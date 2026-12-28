package org.easyssf.transmitter.spring.boot.health;

import java.time.Duration;

import org.easyssf.transmitter.outbox.SsfOutboxHealth;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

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

    private final SsfOutboxHealth outbox;

    public SsfTransmitterHealthIndicator(SsfOutboxStore outbox) {
        this.outbox = new SsfOutboxHealth(outbox);
    }

    /**
     * @param outbox the outbox of the transmitter
     * @param maxAge for how long an answer is given again without asking the outbox; zero
     * to ask every time
     */
    public SsfTransmitterHealthIndicator(SsfOutboxStore outbox, Duration maxAge) {
        this.outbox = new SsfOutboxHealth(outbox, maxAge);
    }

    @Override
    public Health health() {
        return this.outbox.failure()
            .map((failure) -> Health.down(failure).build())
            .orElseGet(() -> Health.up().build());
    }

}
