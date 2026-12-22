package org.easyssf.transmitter.delivery;

import java.util.Collection;
import java.util.Map;

/**
 * The SETs of each stream that were not delivered yet, for both delivery methods. A SET
 * stays until it is acknowledged: by the {@code ack} of a poll request (RFC 8936, section
 * 2.4) or by the receiver accepting a push (RFC 8935, section 2.2).
 *
 * <p>
 * A stream is named by the issuer of its transmitter and its identifier, which is unique
 * for that issuer only: a queue may be shared by several transmitters.
 *
 * <p>
 * This is where a transactional outbox takes over: an implementation that stores the SET
 * in the transaction of the business operation that caused it.
 */
public interface SsfEventQueue {

    /**
     * Adds a signed SET to the end of the queue of the stream.
     */
    void enqueue(String issuer, String streamId, String jti, String encodedSet);

    /**
     * @return up to {@code maxEvents} SETs of the stream by {@code jti}, oldest first;
     * they stay in the queue
     */
    Map<String, String> peek(String issuer, String streamId, int maxEvents);

    /**
     * Removes the SETs with the given {@code jti}s; unknown ones are ignored.
     */
    void acknowledge(String issuer, String streamId, Collection<String> jtis);

    /**
     * @return the number of SETs waiting for the stream
     */
    int size(String issuer, String streamId);

    /**
     * Drops everything that waits for the stream.
     */
    void clear(String issuer, String streamId);

}
