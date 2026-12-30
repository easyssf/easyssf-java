package org.easyssf.transmitter.outbox;

import java.time.Duration;
import java.util.List;

import org.easyssf.core.support.SsfAssert;

/**
 * How long to wait after a failed attempt, and after how many attempts to give up.
 *
 * @param maxAttempts how often an entry is tried at most; the failure of the last attempt
 * gives it up
 * @param delays how long to wait after the first failed attempt, after the second, and so
 * on; after more failures than there are delays the last one is used
 */
public record SsfOutboxBackoff(
        int maxAttempts,
        List<Duration> delays
) {

    /**
     * Nine attempts within about 31 hours: an outage of a receiver over a night and a
     * working day is waited out, a receiver that is gone is given up after that. One
     * attempt more than there are delays, so that the last delay is waited as well.
     */
    public static final SsfOutboxBackoff DEFAULT = new SsfOutboxBackoff(9,
            List.of(Duration.ofSeconds(1), Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(2),
                    Duration.ofMinutes(10), Duration.ofHours(1), Duration.ofHours(6), Duration.ofHours(24)));

    public SsfOutboxBackoff {
        SsfAssert.isTrue(maxAttempts >= 1, "maxAttempts must be at least 1");
        SsfAssert.isTrue(delays != null && !delays.isEmpty(), "delays must not be empty");
        delays = List.copyOf(delays);
        SsfAssert.isTrue(delays.stream().noneMatch(Duration::isNegative), "delays must not be negative");
    }

    /**
     * @param attempts the attempts made so far, the failed one included
     * @return whether that was the last one
     */
    public boolean isExhausted(int attempts) {
        return attempts >= this.maxAttempts;
    }

    /**
     * @param attempts the attempts made so far, the failed one included; at least 1
     * @return how long to wait before the next one
     */
    public Duration delayAfter(int attempts) {
        return this.delays.get(Math.clamp(attempts, 1, this.delays.size()) - 1);
    }

    /**
     * @return how long an entry that fails every time takes from its first attempt to its
     * last. The age entries may reach ({@link SsfOutboxSettings#pendingMaxAge()}) has to
     * be above this, or entries are given up while they still have attempts.
     */
    public Duration maxRetryDuration() {
        Duration total = Duration.ZERO;
        for (int attempt = 1; attempt < this.maxAttempts; attempt++) {
            total = total.plus(delayAfter(attempt));
        }
        return total;
    }

}
