package org.easyssf.transmitter.delivery.poll;

import java.util.Map;

/**
 * Answers the poll requests of receivers (RFC 8936): what stands behind the poll endpoint
 * of a transmitter. An application replaces it to answer in another way, to hold a
 * request until there is something to deliver (long polling, section 2.2) for example, or
 * to count what its receivers fetch.
 */
public interface SsfPollService {

    /**
     * Answers a poll request (RFC 8936, section 2.2): removes what the receiver
     * acknowledges or reports as erroneous, and returns what waits.
     * @param receiver the receiver that polls
     * @param streamId the stream it polls, which has to be one of its own
     * @param request the poll request: {@code maxEvents}, {@code returnImmediately},
     * {@code ack}, {@code setErrs}; {@code null} for an empty one
     * @return the poll response: {@code sets} and {@code moreAvailable}
     * @throws org.easyssf.transmitter.stream.SsfTransmitterException if the receiver has
     * no such stream, the stream is not polled or the request is not one
     */
    Map<String, Object> poll(String receiver, String streamId, Map<String, Object> request);

}
