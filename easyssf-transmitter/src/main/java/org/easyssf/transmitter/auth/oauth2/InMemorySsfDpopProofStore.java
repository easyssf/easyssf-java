package org.easyssf.transmitter.auth.oauth2;

import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.core.support.SsfAssert;

/**
 * Remembers the DPoP proofs that were used in the memory of this process, each until it
 * is too old to be accepted. At most {@value #DEFAULT_MAX_PROOFS} by default: a store
 * that is full refuses further proofs until older ones are forgotten, rather than
 * forgetting one that could be used again.
 */
public final class InMemorySsfDpopProofStore implements SsfDpopProofStore {

    /**
     * How many proofs are remembered at a time by default.
     */
    public static final int DEFAULT_MAX_PROOFS = 100_000;

    private final ConcurrentHashMap<String, Instant> used = new ConcurrentHashMap<>();

    private final InstantSource clock;

    private final int maxProofs;

    /** when the proofs that are too old were last looked for */
    private final AtomicReference<Instant> tidied = new AtomicReference<>(Instant.MIN);

    public InMemorySsfDpopProofStore() {
        this(InstantSource.system(), DEFAULT_MAX_PROOFS);
    }

    /**
     * @param clock tells the time
     * @param maxProofs how many proofs are remembered at a time
     */
    public InMemorySsfDpopProofStore(InstantSource clock, int maxProofs) {
        SsfAssert.notNull(clock, "clock must not be null");
        SsfAssert.isTrue(maxProofs > 0, "maxProofs must be positive");
        this.clock = clock;
        this.maxProofs = maxProofs;
    }

    @Override
    public boolean firstUse(String proofId, Instant until) {
        SsfAssert.hasText(proofId, "proofId must not be empty");
        SsfAssert.notNull(until, "until must not be null");
        Instant now = this.clock.instant();
        Instant last = this.tidied.get();
        // once a second at most, and whenever there is no room
        if ((this.used.size() >= this.maxProofs || last.plusSeconds(1).isBefore(now))
                && this.tidied.compareAndSet(last, now)) {
            this.used.values().removeIf((expiry) -> !expiry.isAfter(now));
        }
        if (this.used.size() >= this.maxProofs) {
            return false;
        }
        return this.used.putIfAbsent(proofId, until) == null;
    }

    /**
     * @return how many proofs are remembered
     */
    public int size() {
        return this.used.size();
    }

}
