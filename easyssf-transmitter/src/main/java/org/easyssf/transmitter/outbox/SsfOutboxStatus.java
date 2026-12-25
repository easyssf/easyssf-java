package org.easyssf.transmitter.outbox;

import java.util.EnumSet;
import java.util.Set;

/**
 * Where an entry of the outbox stands.
 *
 * <pre>
 *     PENDING - delivered -&gt; DELIVERED
 *     PENDING - attempts used up, refused, too old -&gt; DEAD_LETTER
 *     PENDING - the stream was paused -&gt; HELD
 *     HELD    - the stream was enabled -&gt; PENDING
 *     DELIVERED, DEAD_LETTER - requeued -&gt; PENDING
 * </pre>
 */
public enum SsfOutboxStatus {

    /**
     * Waits for delivery: pushed once it is due, or handed out with the next poll.
     */
    PENDING,

    /**
     * Waits for its stream to be enabled again; a paused stream keeps its events (SSF
     * 1.0, section 8.1.2).
     */
    HELD,

    /**
     * The receiver took it. Kept for a while so that the same SET is not queued twice.
     */
    DELIVERED,

    /**
     * Was not delivered and is not tried again: the receiver refused it, the attempts
     * were used up, or it waited too long. Kept for a while for whoever operates the
     * transmitter.
     */
    DEAD_LETTER;

    /**
     * The statuses of an entry that still waits.
     */
    public static final Set<SsfOutboxStatus> QUEUED = Set.copyOf(EnumSet.of(PENDING, HELD));

    /**
     * The statuses of an entry nothing happens to any more, from which it can be
     * {@linkplain SsfOutboxStore#requeue requeued}.
     */
    public static final Set<SsfOutboxStatus> TERMINAL = Set.copyOf(EnumSet.of(DELIVERED, DEAD_LETTER));

    public boolean isQueued() {
        return QUEUED.contains(this);
    }

}
