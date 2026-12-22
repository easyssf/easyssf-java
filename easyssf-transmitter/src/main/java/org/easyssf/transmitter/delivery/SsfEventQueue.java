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
     * Adds a signed SET to the end of the queue of a stream.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     * @param jti the {@code jti} of the SET, by which it is acknowledged
     * @param encodedSet the SET in JWS compact serialization
     */
    void enqueue(String issuer, String streamId, String jti, String encodedSet);

    /**
     * Reads the oldest SETs of a stream without removing them.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     * @param maxEvents how many SETs to return at most; none for 0
     * @return the SETs by their {@code jti}, oldest first; empty if nothing waits
     */
    Map<String, String> peek(String issuer, String streamId, int maxEvents);

    /**
     * Removes SETs of a stream: they were delivered, or the receiver refused them.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     * @param jtis the {@code jti}s of the SETs, in any order; one that does not wait is
     * ignored
     */
    void acknowledge(String issuer, String streamId, Collection<String> jtis);

    /**
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     * @return the number of SETs waiting for the stream
     */
    int size(String issuer, String streamId);

    /**
     * Drops everything that waits for a stream: it was deleted or disabled.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     */
    void clear(String issuer, String streamId);

}
