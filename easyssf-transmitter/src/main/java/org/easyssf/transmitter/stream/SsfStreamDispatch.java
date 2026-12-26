package org.easyssf.transmitter.stream;

import java.time.Duration;
import java.util.Map;

/**
 * What the stream service asks of whatever gets events to the streams: to send an event
 * about a stream itself, and to hear what became of a stream. The dispatcher of a
 * transmitter is this; the stream service knows it by this interface only, so that
 * delivering depends on streams and not the other way round.
 */
public interface SsfStreamDispatch {

    /**
     * Sends an event to one stream, whatever its receiver registered: an event about the
     * stream itself, such as a verification event (SSF 1.0, section 8.1.4.1). A disabled
     * stream gets the event that says so and, unless the transmitter holds it back, a
     * verification event; nothing else.
     * @param stream the stream
     * @param eventType the event type (alias or URI)
     * @param subjectId the subject identifier of the SET
     * @param payload the event payload, may be {@code null}
     * @return the {@code jti} of the SET, {@code null} if the stream is disabled and does
     * not get the event
     */
    String dispatch(SsfEventStream stream, String eventType, Map<String, Object> subjectId,
            Map<String, Object> payload);

    /**
     * Sends an event to one stream that is to be pushed a little later, see
     * {@link #dispatch(SsfEventStream, String, Map, Map)}: the verification event of a
     * stream that was just created. By default it is sent at once.
     * @param delay how long to wait before the event is pushed, {@code null} or zero for
     * not at all
     */
    default String dispatch(SsfEventStream stream, String eventType, Map<String, Object> subjectId,
            Map<String, Object> payload, Duration delay) {
        return dispatch(stream, eventType, subjectId, payload);
    }

    /**
     * The status or the delivery of a stream changed.
     * @param stream the stream as it is now
     */
    void streamChanged(SsfEventStream stream);

    /**
     * A stream was deleted.
     * @param stream the stream as it was
     */
    void streamDeleted(SsfEventStream stream);

}
