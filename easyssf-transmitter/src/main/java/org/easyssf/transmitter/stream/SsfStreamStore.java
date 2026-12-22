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
     * @param issuer the issuer of the transmitter
     */
    Optional<SsfEventStream> find(String issuer, String streamId);

    /**
     * @param issuer the issuer of the transmitter
     * @return the streams of the receiver at that transmitter, oldest first
     */
    List<SsfEventStream> findByReceiver(String issuer, String receiver);

    /**
     * @param issuer the issuer of the transmitter
     * @return all streams of that transmitter, oldest first
     */
    List<SsfEventStream> findAll(String issuer);

    /**
     * Adds the stream or replaces the one with its identifier, for the issuer of its
     * configuration.
     */
    void save(SsfEventStream stream);

    /**
     * @param issuer the issuer of the transmitter
     * @return whether there was such a stream
     */
    boolean delete(String issuer, String streamId);

}
