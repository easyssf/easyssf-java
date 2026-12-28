package org.easyssf.transmitter.delivery;

import java.time.Duration;

import org.easyssf.transmitter.stream.SsfEventStream;

/**
 * Takes the signed SETs of a transmitter and sees that they reach their receivers. The
 * {@link SsfEventDispatcher dispatcher} decides which stream gets an event and signs a
 * SET for it; from there on it is this.
 *
 * <p>
 * The default is {@link SsfOutboxSetDelivery}: an outbox the SETs are pushed from (RFC
 * 8935) and fetched from (RFC 8936). An application replaces it to deliver through what
 * it has: a topic of Kafka with the receiver as its key and consumers that push with a
 * {@link org.easyssf.transmitter.delivery.push.SsfSetPusher}, for example.
 * {@link #routing(SsfSetDelivery, SsfSetDelivery)} does so for pushed streams only.
 *
 * <p>
 * A replacement keeps three promises of the specification: a paused stream keeps its
 * events and a disabled one does not get any (SSF 1.0, section 8.1.2), and nothing is
 * delivered to a stream that was deleted. It hears about each through
 * {@link #streamChanged(SsfEventStream)} and {@link #streamDeleted(SsfEventStream)}; one
 * that looks at the stream when it delivers needs neither.
 */
public interface SsfSetDelivery extends AutoCloseable {

    /**
     * Takes a SET for a stream. A paused stream gets the SET when it is enabled again,
     * and a disabled one is not called for, with one exception: a SET about the stream
     * itself is delivered whatever the status. That is the stream updated event, which
     * tells the receiver of the status (SSF 1.0, section 8.1.5), and the verification
     * event unless the transmitter holds it back
     * ({@code SsfTransmitterSettings#statusIndependentEventTypes(boolean)}).
     *
     * <p>
     * An implementation on a database may take part in a transaction of the caller, so
     * that an event is delivered if and only if what caused it was stored.
     * @param stream the stream the SET is for, with its issuer, receiver and delivery
     * @param jti the {@code jti} of the SET, by which a receiver acknowledges it
     * @param eventType the event type of the SET, as a URI
     * @param encodedSet the SET in JWS compact serialization
     * @return whether the SET was taken: {@code false} if the stream had a SET with this
     * {@code jti} already, as it has when the same event is published twice at the same
     * moment under one idempotency key. A delivery that cannot tell says {@code true}
     */
    boolean deliver(SsfEventStream stream, String jti, String eventType, String encodedSet);

    /**
     * Takes a SET for a stream that is to be pushed a little later: the verification
     * event of a stream that was just created, which should not arrive before its
     * receiver knows the stream. An implementation that cannot wait delivers at once,
     * which is what this does by default.
     * @param delay how long to wait before the SET is pushed, {@code null} or zero for
     * not at all
     * @see #deliver(SsfEventStream, String, String, String)
     */
    default boolean deliver(SsfEventStream stream, String jti, String eventType, String encodedSet, Duration delay) {
        return deliver(stream, jti, eventType, encodedSet);
    }

    /**
     * Whether a SET was taken for a stream before, delivered or not: asked for an event
     * that is published under an idempotency key, so that the SET it was the first time
     * is not signed again only to be dropped. A delivery that does not remember says no,
     * which is what this does by default; it is then handed the same SET again.
     * @param stream the stream
     * @param jti the {@code jti} of the SET
     */
    default boolean hasTaken(SsfEventStream stream, String jti) {
        return false;
    }

    /**
     * Takes a SET back that was just handed over and is not delivered yet: its publisher
     * fails, and what it publishes again is to be the only SET of the event. A delivery
     * that cannot take a SET back says no, which is what this does by default.
     * @param stream the stream
     * @param jti the {@code jti} of the SET
     * @return whether the SET was taken back and is not delivered
     */
    default boolean withdraw(SsfEventStream stream, String jti) {
        return false;
    }

    /**
     * Something that waited is due before its time: entries that whoever operates the
     * transmitter queued anew. A delivery that looks for what is due by itself needs not
     * do anything, which is what this does by default.
     */
    default void wake() {
    }

    /**
     * The status or the delivery of a stream changed: it was paused, enabled, disabled,
     * or is pushed to where it was polled.
     * @param stream the stream as it is now
     */
    void streamChanged(SsfEventStream stream);

    /**
     * A stream was deleted: what waits for it is not delivered any more.
     * @param stream the stream as it was
     */
    void streamDeleted(SsfEventStream stream);

    /**
     * Stops delivering. What waits stays where it is kept.
     */
    @Override
    default void close() {
    }

    /**
     * @param push takes the SETs of streams that are pushed to
     * @param poll takes the SETs of streams whose receiver fetches them. Acknowledging in
     * any order (RFC 8936, section 2.4) needs entries that are found by their
     * {@code jti}, which an outbox has and a log has not
     * @return a delivery that hands each SET to the one of the two that is for the
     * delivery method of its stream, and tells both about every change
     */
    static SsfSetDelivery routing(SsfSetDelivery push, SsfSetDelivery poll) {
        return new SsfSetDelivery() {

            @Override
            public boolean deliver(SsfEventStream stream, String jti, String eventType, String encodedSet) {
                return (stream.isPush() ? push : poll).deliver(stream, jti, eventType, encodedSet);
            }

            @Override
            public boolean deliver(SsfEventStream stream, String jti, String eventType, String encodedSet,
                    Duration delay) {
                return (stream.isPush() ? push : poll).deliver(stream, jti, eventType, encodedSet, delay);
            }

            @Override
            public boolean hasTaken(SsfEventStream stream, String jti) {
                return (stream.isPush() ? push : poll).hasTaken(stream, jti);
            }

            @Override
            public boolean withdraw(SsfEventStream stream, String jti) {
                return (stream.isPush() ? push : poll).withdraw(stream, jti);
            }

            @Override
            public void wake() {
                push.wake();
                poll.wake();
            }

            @Override
            public void streamChanged(SsfEventStream stream) {
                push.streamChanged(stream);
                poll.streamChanged(stream);
            }

            @Override
            public void streamDeleted(SsfEventStream stream) {
                push.streamDeleted(stream);
                poll.streamDeleted(stream);
            }

            @Override
            public void close() {
                try {
                    push.close();
                }
                finally {
                    poll.close();
                }
            }

        };
    }

}
