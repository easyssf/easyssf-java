package org.easyssf.transmitter.stream;

import java.util.List;
import java.util.Optional;

/**
 * Keeps the event streams of transmitters. Every operation names the issuer of the
 * transmitter it is for: a store may be shared by several transmitters, one per tenant,
 * and what belongs to one must not be seen by another. The identifier of a stream is
 * unique for its issuer only.
 */
public interface SsfStreamStore {

    /**
     * Looks up a stream of a transmitter.
     * @param issuer the issuer of the transmitter
     * @param streamId the identifier of the stream ({@code stream_id})
     * @return the stream, empty if that transmitter has no stream with the identifier,
     * also when another transmitter has one
     */
    Optional<SsfEventStream> find(String issuer, String streamId);

    /**
     * The streams a receiver has at a transmitter.
     * @param issuer the issuer of the transmitter
     * @param receiver the name of the receiver, as the {@code SsfReceiverAuthenticator}
     * gives it; unique for that transmitter only
     * @return the streams of the receiver at that transmitter, oldest first; empty if it
     * has none
     */
    List<SsfEventStream> findByReceiver(String issuer, String receiver);

    /**
     * All streams of a transmitter, whichever receiver they belong to: what an event is
     * published to.
     * @param issuer the issuer of the transmitter
     * @return the streams of that transmitter, oldest first; empty if it has none
     */
    List<SsfEventStream> findAll(String issuer);

    /**
     * Adds a stream, or replaces the one with its identifier.
     * @param stream the stream; the transmitter it belongs to is the
     * {@link SsfEventStream#issuer() issuer} of its configuration and its identifier the
     * {@link SsfEventStream#streamId() stream_id}
     */
    void save(SsfEventStream stream);

    /**
     * Removes a stream of a transmitter.
     * @param issuer the issuer of the transmitter
     * @param streamId the identifier of the stream ({@code stream_id})
     * @return whether that transmitter had such a stream
     */
    boolean delete(String issuer, String streamId);

}
