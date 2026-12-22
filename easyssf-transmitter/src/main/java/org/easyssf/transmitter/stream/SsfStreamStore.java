package org.easyssf.transmitter.stream;

import java.util.List;
import java.util.Optional;

/**
 * Keeps the event streams of the transmitter.
 */
public interface SsfStreamStore {

    Optional<SsfEventStream> find(String streamId);

    /**
     * @return the streams of the receiver, oldest first
     */
    List<SsfEventStream> findByReceiver(String receiver);

    /**
     * @return all streams, oldest first
     */
    List<SsfEventStream> findAll();

    /**
     * Adds the stream or replaces the one with its identifier.
     */
    void save(SsfEventStream stream);

    /**
     * @return whether there was such a stream
     */
    boolean delete(String streamId);

}
