package org.easyssf.transmitter.outbox;

import java.time.Duration;

import org.easyssf.core.support.SsfAssert;

/**
 * What a tick of a {@link SsfOutboxDrainer drainer} asks the store for: the entries of a
 * kind that are due, to hold for a while.
 *
 * @param kind the kind of the entries
 * @param issuer the issuer whose entries are meant, {@code null} for those of every
 * issuer
 * @param token the token of the tick, by which it finds and settles what it claimed
 * @param lease how long the tick may hold the entries; after that they are due again
 * @param limit how many entries to claim at most
 * @param perOwnerLimit how many entries of one owner to take before those of the next, so
 * that one destination cannot fill the batch; 0 for the oldest entries whoever owns them
 */
public record SsfOutboxClaim(String kind, String issuer, String token, Duration lease, int limit, int perOwnerLimit) {

    public SsfOutboxClaim {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.hasText(token, "token must not be empty");
        SsfAssert.isTrue(lease != null && lease.isPositive(), "lease must be positive");
        SsfAssert.isTrue(limit > 0, "limit must be positive");
        SsfAssert.isTrue(perOwnerLimit >= 0, "perOwnerLimit must not be negative");
    }

}
