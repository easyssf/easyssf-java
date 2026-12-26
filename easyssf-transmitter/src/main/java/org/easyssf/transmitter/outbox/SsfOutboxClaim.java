package org.easyssf.transmitter.outbox;

import java.time.Duration;
import java.util.Set;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.lock.SsfTransmitterLock;

/**
 * What a tick of a {@link SsfOutboxDrainer drainer} asks the store for: the entries of a
 * kind that are due, to hold for a while.
 *
 * <p>
 * There are two ways to claim. A <b>batch</b> takes the oldest due entries, several of
 * one owner if there are; it relies on a {@link SsfTransmitterLock lock} to keep two
 * ticks from claiming at the same instant. <b>Heads only</b> takes of every owner its
 * oldest due entry and nothing of an owner that has an entry under way. Such claims may
 * be made by many drainers at the same time, without a lock, and a store on a database
 * lets each of them pass over the rows another one is taking ({@code SKIP LOCKED}).
 *
 * @param kind the kind of the entries
 * @param issuer the issuer whose entries are meant, {@code null} for those of every
 * issuer
 * @param token the token of the tick, by which it finds and settles what it claimed
 * @param lease how long the tick may hold the entries; after that they are due again
 * @param limit how many entries to claim at most
 * @param perOwnerLimit for a batch: how many entries of one owner to take before those of
 * the next, so that one destination cannot fill the batch; 0 for the oldest entries
 * whoever owns them
 * @param headsOnly whether to claim the oldest due entry of each owner only
 * @param excludedOwners owners to claim nothing of: the ones a tick has tried in vain
 */
public record SsfOutboxClaim(
        String kind,
        String issuer,
        String token,
        Duration lease,
        int limit,
        int perOwnerLimit,
        boolean headsOnly,
        Set<SsfOutboxOwner> excludedOwners
) {

    public SsfOutboxClaim {
        SsfAssert.hasText(kind, "kind must not be empty");
        SsfAssert.hasText(token, "token must not be empty");
        SsfAssert.isTrue(lease != null && lease.isPositive(), "lease must be positive");
        SsfAssert.isTrue(limit > 0, "limit must be positive");
        SsfAssert.isTrue(perOwnerLimit >= 0, "perOwnerLimit must not be negative");
        excludedOwners = (excludedOwners != null) ? Set.copyOf(excludedOwners) : Set.of();
    }

    /**
     * A batch.
     */
    public SsfOutboxClaim(String kind, String issuer, String token, Duration lease, int limit, int perOwnerLimit) {
        this(kind, issuer, token, lease, limit, perOwnerLimit, false, Set.of());
    }

    /**
     * @return a claim for the oldest due entry of each owner
     */
    public static SsfOutboxClaim heads(String kind, String issuer, String token, Duration lease, int limit,
            Set<SsfOutboxOwner> excludedOwners) {
        return new SsfOutboxClaim(kind, issuer, token, lease, limit, 0, true, excludedOwners);
    }

}
