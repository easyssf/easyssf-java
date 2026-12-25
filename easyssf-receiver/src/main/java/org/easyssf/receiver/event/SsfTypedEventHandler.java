package org.easyssf.receiver.event;

import org.easyssf.core.event.SsfEvent;

/**
 * Reacts to the events of one type: a family such as
 * {@link org.easyssf.core.caep.SsfCaepEvent}, or an event type of the application's own
 * that implements {@link SsfEvent}.
 * {@link SsfEventHandler#forEvents(Class, SsfTypedEventHandler)} makes an
 * {@link SsfEventHandler} of it, which is what the receiver is given.
 *
 * <p>
 * What {@link SsfEventHandler} says about handling at least once holds here as well.
 *
 * @param <T> the type of the events
 */
@FunctionalInterface
public interface SsfTypedEventHandler<T extends SsfEvent> {

    /**
     * Handles one event of a SET. Throwing makes the receiver report a failure to the
     * transmitter, which is then expected to deliver the SET again, with all its events.
     * @param event the event, with the accessors of its type
     * @param eventContext the SET the event came in: its subject, issuer and {@code jti}
     */
    void handle(T event, SsfEventContext eventContext);

}
