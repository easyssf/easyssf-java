package org.easyssf.transmitter.delivery.poll;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.SsfTransmitterException;
import org.easyssf.transmitter.SsfTransmitterException.Reason;
import org.easyssf.transmitter.SsfTransmitterSettings;
import org.easyssf.transmitter.delivery.SsfEventQueue;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamReaderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link SsfPollService} that answers from the {@link SsfEventQueue} at once, also for
 * {@code returnImmediately: false}: long polling is optional (RFC 8936, section 2.2), and
 * this one does not hold requests. A SET the receiver reports an error for is not sent
 * again, as the receiver would refuse it again. A paused or disabled stream returns
 * nothing.
 */
public class DefaultSsfPollService implements SsfPollService {

    private static final Logger logger = LoggerFactory.getLogger(DefaultSsfPollService.class);

    private final SsfTransmitterSettings settings;

    private final SsfStreamReaderService streams;

    private final SsfEventQueue eventQueue;

    /**
     * @param settings the settings of the transmitter: its issuer, and the most SETs a
     * poll response carries
     * @param streams finds the stream of a receiver
     * @param eventQueue where the SETs of the streams wait
     */
    public DefaultSsfPollService(SsfTransmitterSettings settings, SsfStreamReaderService streams,
            SsfEventQueue eventQueue) {
        SsfAssert.notNull(settings, "settings must not be null");
        SsfAssert.notNull(streams, "streams must not be null");
        SsfAssert.notNull(eventQueue, "eventQueue must not be null");
        this.settings = settings;
        this.streams = streams;
        this.eventQueue = eventQueue;
    }

    @Override
    public Map<String, Object> poll(String receiver, String streamId, Map<String, Object> request) {
        SsfEventStream stream = this.streams.getEventStream(receiver, streamId);
        if (stream.isPush()) {
            throw new SsfTransmitterException(Reason.NOT_FOUND, "The stream is not polled");
        }
        Map<String, Object> poll = (request != null) ? request : Map.of();
        List<String> acknowledged = strings(poll.get("ack"), "ack");
        if (!acknowledged.isEmpty()) {
            this.eventQueue.acknowledge(this.settings.issuer(), stream.streamId(), acknowledged);
        }
        if (poll.get("setErrs") != null) {
            if (!(poll.get("setErrs") instanceof Map<?, ?> errors)) {
                throw new SsfTransmitterException(Reason.INVALID_REQUEST, "setErrs must be an object");
            }
            // the receiver would report the same error for the same SET again
            errors.forEach((jti, error) -> logger.warn("The receiver of stream " + stream.streamId()
                    + " reported an error for SET " + jti + ": " + error + "; it is not sent again"));
            this.eventQueue.acknowledge(this.settings.issuer(), stream.streamId(),
                    errors.keySet().stream().map(String::valueOf).toList());
        }
        int maxEvents = this.settings.maxPollEvents();
        if (poll.get("maxEvents") != null) {
            if (!(poll.get("maxEvents") instanceof Number number) || number.intValue() < 0) {
                throw new SsfTransmitterException(Reason.INVALID_REQUEST, "maxEvents must not be negative");
            }
            maxEvents = Math.min(number.intValue(), this.settings.maxPollEvents());
        }
        Map<String, String> sets = stream.isEnabled()
                ? this.eventQueue.peek(this.settings.issuer(), stream.streamId(), maxEvents) : Map.of();
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("sets", sets);
        response.put("moreAvailable",
                stream.isEnabled() && this.eventQueue.size(this.settings.issuer(), stream.streamId()) > sets.size());
        return response;
    }

    private static List<String> strings(Object value, String name) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof Collection<?> values) || !values.stream().allMatch(String.class::isInstance)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, name + " must be an array of strings");
        }
        return values.stream().map(String.class::cast).toList();
    }

}
