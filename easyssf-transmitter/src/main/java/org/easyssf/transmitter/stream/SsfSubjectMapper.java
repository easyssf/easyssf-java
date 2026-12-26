package org.easyssf.transmitter.stream;

import java.util.Map;

import org.easyssf.core.subject.SsfSubject;

/**
 * Says how a receiver knows a subject. An application publishes an event about a subject
 * as it knows it itself; by default every receiver gets that subject as it is. An
 * application whose receivers know its subjects by other identifiers plugs this in:
 * pairwise identifiers, where every receiver has an identifier of its own for a user so
 * that two receivers cannot tell that they hear about the same one; an identifier in
 * another format for a receiver that asks for one; or nothing at all for a receiver that
 * has no business with the subject.
 *
 * <p>
 * It works in both directions, and the two have to fit: {@link #toReceiver} gives the
 * subject identifier of a SET for a stream, and {@link #fromReceiver} takes a subject a
 * receiver names when it adds or removes one (SSF 1.0, section 8.1.3) back to the one the
 * application publishes, which is what the streams are asked for when an event comes.
 */
@FunctionalInterface
public interface SsfSubjectMapper {

    /**
     * Every receiver knows a subject as the application does.
     */
    SsfSubjectMapper IDENTITY = (context, subject) -> subject.raw();

    /**
     * The subject identifier a receiver gets for a subject of the application: the
     * {@code sub_id} of a SET (SSF 1.0, section 4.1.2), and whatever else in an event
     * names a subject and is mapped through {@link SsfEventMappingContext#toReceiver}.
     * @param context the stream and its receiver, with the client the receiver is, and
     * the event type
     * @param subject a subject as the application knows it: the one of the event, or one
     * from its payload
     * @return the subject identifier for that receiver (RFC 9493, or a complex subject);
     * {@code null} or empty if the receiver is not to hear about this subject. For the
     * subject of an event the stream gets no SET then
     */
    Map<String, Object> toReceiver(SsfEventMappingContext context, SsfSubject subject);

    /**
     * The subject as the application publishes it, for a subject a receiver names when it
     * adds one to its stream or removes one from it. By default the subject as it is.
     * @param context the stream and its receiver; it is about no event, so
     * {@link SsfEventMappingContext#eventType()} is {@code null}
     * @param subject the subject identifier as the receiver sent it
     * @return the subject the application publishes events about; {@code null} if the
     * receiver names a subject that is none of its own, which is answered with 404
     */
    default Map<String, Object> fromReceiver(SsfEventMappingContext context, Map<String, Object> subject) {
        return subject;
    }

}
