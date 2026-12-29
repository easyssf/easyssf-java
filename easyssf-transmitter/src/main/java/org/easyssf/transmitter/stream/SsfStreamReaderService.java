package org.easyssf.transmitter.stream;

import java.util.List;

import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamStatus;

/**
 * What can be read of the streams of a transmitter (SSF 1.0, sections 8.1.1.2 and
 * 8.1.2.1) without HTTP: the configuration and the status of the streams of a receiver.
 * Every operation names the receiver that asks, and a receiver reaches its own streams
 * only. Nothing here changes a stream: it is what a receiver with read access
 * ({@code ssf.read}) may do.
 *
 * @see SsfStreamManagementService
 */
public interface SsfStreamReaderService {

    /**
     * The streams of a receiver (SSF 1.0, section 8.1.1.2).
     */
    List<SsfStreamConfiguration> getStreams(String receiver);

    /**
     * @throws SsfTransmitterException if the receiver has no such stream
     */
    SsfStreamConfiguration getStream(String receiver, String streamId);

    /**
     * The status of a stream (SSF 1.0, section 8.1.2.1).
     */
    SsfStreamStatus getStatus(String receiver, String streamId);

    /**
     * The stream of a receiver as the transmitter keeps it, with what the receiver does
     * not see of it.
     * @throws SsfTransmitterException if the receiver has no such stream
     */
    SsfEventStream getEventStream(String receiver, String streamId);

    /**
     * Reads a stream again that was read with {@link #getEventStream(String, String)} a
     * moment ago, to see what became of it meanwhile: its status and its generation. Its
     * receiver was seen with the first look and is not counted as seen again.
     * @param stream the stream as it was read
     * @return the stream as it is now
     * @throws org.easyssf.transmitter.SsfTransmitterException if it is gone
     */
    default SsfEventStream refresh(SsfEventStream stream) {
        return getEventStream(stream.receiver(), stream.streamId());
    }

}
