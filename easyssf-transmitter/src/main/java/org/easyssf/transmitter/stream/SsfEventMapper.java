package org.easyssf.transmitter.stream;

import java.util.Map;

import org.easyssf.core.support.SsfAssert;

/**
 * Says what the payload of an event is for a receiver. The subject of a SET is mapped by
 * the {@link SsfSubjectMapper}; this is for what the payload of an event says besides: a
 * member that names a subject too and has to name it as the receiver knows it, or a
 * member one receiver gets and another does not.
 *
 * <p>
 * A subject in the payload is mapped with {@link SsfEventMappingContext#toReceiver},
 * which applies the subject mapper of the transmitter, so that the receiver finds the
 * same identifier there as in {@code sub_id}:
 *
 * <pre>{@code
 * SsfEventMapper mapper = (context, payload) -> {
 *     if (!(payload.get("actor") instanceof Map<?, ?> actor)) {
 *         return payload;
 *     }
 *     Map<String, Object> mapped = new LinkedHashMap<>(payload);
 *     mapped.put("actor", context.toReceiver(SsfSubject.from(actor)));
 *     return mapped;
 * };
 * }</pre>
 *
 * <p>
 * It is not asked for the events about a stream itself, the verification and the stream
 * updated event (SSF 1.0, sections 8.1.4.1 and 8.1.5).
 */
@FunctionalInterface
public interface SsfEventMapper {

    /**
     * Every receiver gets the payload as the application published it.
     */
    SsfEventMapper IDENTITY = (context, payload) -> payload;

    /**
     * The payload of an event in the SET a stream gets.
     * @param context the stream and its receiver, the event type and the subject of the
     * event
     * @param payload the payload as the application published it, never {@code null} and
     * not to be changed: return another map for another payload
     * @return the payload for that receiver, which may be empty; {@code null} if the
     * receiver is not to get the event, and the stream gets no SET then
     */
    Map<String, Object> toReceiver(SsfEventMappingContext context, Map<String, Object> payload);

    /**
     * @param next the mapper that gets what this one made of a payload
     * @return a mapper that asks this one and then the next; a receiver that one of them
     * keeps an event from does not get it, and the next is not asked then
     */
    default SsfEventMapper andThen(SsfEventMapper next) {
        SsfAssert.notNull(next, "next must not be null");
        return (context, payload) -> {
            Map<String, Object> mapped = toReceiver(context, payload);
            return (mapped != null) ? next.toReceiver(context, mapped) : null;
        };
    }

}
