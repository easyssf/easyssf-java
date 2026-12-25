package org.easyssf.transmitter.outbox;

/**
 * The kinds of entries the transmitter writes into the outbox. A kind names who delivers
 * an entry; an application that keeps entries of its own in the same outbox gives them a
 * kind of its own.
 */
public final class SsfOutboxKinds {

    /**
     * A SET that is pushed to its receiver (RFC 8935).
     */
    public static final String PUSH = "ssf-push";

    /**
     * A SET its receiver fetches (RFC 8936).
     */
    public static final String POLL = "ssf-poll";

    private SsfOutboxKinds() {
    }

}
