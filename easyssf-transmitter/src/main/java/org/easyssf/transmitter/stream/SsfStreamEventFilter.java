package org.easyssf.transmitter.stream;

import org.easyssf.core.subject.SsfSubject;

/**
 * Decides whether an event about a subject is one for a stream at all. SSF 1.0 leaves to
 * the transmitter which subjects are "appropriate for the stream" (section 7.1,
 * {@code default_subjects}), and only the application knows: whether the receiver of the
 * stream may learn about this user, whether the subject belongs to the customer the
 * receiver serves, whether this kind of event is meant for it.
 *
 * <p>
 * The transmitter asks for every stream that would otherwise get the event: one that is
 * not disabled, delivers the event type and, by what its receiver registered, follows the
 * subject or did not leave it out. A stream the filter refuses does not get the event,
 * whatever its receiver registered. Verification events are about the stream itself and
 * not asked for.
 */
@FunctionalInterface
public interface SsfStreamEventFilter {

    /**
     * Lets every event through.
     */
    SsfStreamEventFilter ACCEPT_ALL = (stream, eventType, subject) -> true;

    /**
     * @param stream the stream, with the receiver it belongs to and what the application
     * noted at it ({@link SsfEventStream#metadata()})
     * @param eventType the event type, as a URI
     * @param subject the subject of the event
     * @return whether the stream gets the event
     */
    boolean accepts(SsfEventStream stream, String eventType, SsfSubject subject);

}
