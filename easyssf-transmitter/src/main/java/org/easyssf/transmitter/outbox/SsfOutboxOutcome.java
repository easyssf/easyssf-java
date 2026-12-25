package org.easyssf.transmitter.outbox;

/**
 * What became of the delivery of one entry, and with it what the {@link SsfOutboxDrainer
 * drainer} does with the entry.
 */
public enum SsfOutboxOutcome {

    /**
     * The destination took it: the entry is {@link SsfOutboxStatus#DELIVERED}.
     */
    DELIVERED,

    /**
     * The attempt failed and another one is worth it: the attempt is counted and the
     * entry is due again after the next step of the {@link SsfOutboxBackoff backoff}, or
     * given up when the attempts are used up.
     */
    RETRY,

    /**
     * Nothing was tried, or the destination asked for patience ({@code Retry-After}): the
     * entry is due again at the time the result names and no attempt is counted. What
     * bounds putting off for ever is the age an entry may reach.
     */
    DEFER,

    /**
     * The destination will not take it, now or later: the entry is given up at once.
     */
    DEAD_LETTER,

    /**
     * The destination is gone, a stream that was deleted for example: the entry is given
     * up, and counted apart so that entries that are left behind show.
     */
    ORPHANED

}
