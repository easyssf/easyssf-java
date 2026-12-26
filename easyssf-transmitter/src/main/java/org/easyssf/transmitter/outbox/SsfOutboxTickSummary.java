package org.easyssf.transmitter.outbox;

import java.time.Duration;

/**
 * What one tick of a {@link SsfOutboxDrainer drainer} did.
 *
 * @param kind the kind of the entries
 * @param ran whether the tick ran at all; it does not while another drainer of the same
 * entries is at work
 * @param claimed how many entries it claimed
 * @param delivered how many of them were delivered
 * @param retried how many failed and are tried again
 * @param deferred how many were put off
 * @param deadLettered how many were given up, orphaned ones included
 * @param released how many it handed back without getting to them
 * @param expired how many entries were given up for their age
 * @param purged how many settled entries were removed
 * @param duration how long the tick took
 */
public record SsfOutboxTickSummary(
        String kind,
        boolean ran,
        int claimed,
        int delivered,
        int retried,
        int deferred,
        int deadLettered,
        int released,
        int expired,
        int purged,
        Duration duration
) {

    static SsfOutboxTickSummary skipped(String kind) {
        return new SsfOutboxTickSummary(kind, false, 0, 0, 0, 0, 0, 0, 0, 0, Duration.ZERO);
    }

}
