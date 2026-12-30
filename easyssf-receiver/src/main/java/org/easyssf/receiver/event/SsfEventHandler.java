package org.easyssf.receiver.event;

import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.support.SsfAssert;

/**
 * Reacts to verified security events. Every handler given to the
 * {@link org.easyssf.receiver.set.SsfSetProcessor} is invoked for every SET.
 *
 * <p>
 * A SET is handled at least once, not exactly once, so handlers must be idempotent. A SET
 * is delivered again if any handler failed, and all handlers run again, possibly on
 * another instance of the application; with a shared dedup store a SET is claimed while
 * its handlers run and another instance leaves it alone meanwhile, but an instance that
 * dies after a handler's side effects and before the success is recorded hands the SET to
 * the next instance after a lease. Side effects outside the receiver's stores should be
 * keyed by {@link SsfEventContext#idempotencyKey()}.
 */
@FunctionalInterface
public interface SsfEventHandler {

    /**
     * Handles the given SET. Throwing makes the receiver report a failure to the
     * transmitter, which is then expected to deliver the SET again.
     */
    void handle(SsfEventContext eventContext);

    /**
     * A handler for the events of one type, which is called once for each such event of a
     * SET and not at all for a SET without one:
     *
     * <pre>{@code
     * SsfEventHandler.forEvents(SsfCaepEvent.class, (event, context) -> {
     *     if (event.kind() == SsfCaepEventKind.SESSION_REVOKED) { ... }
     * });
     * }</pre>
     * @param type the type of the events: a family, or
     * {@link org.easyssf.core.event.SsfGenericEvent} for the event types that have no
     * model, or {@link SsfEvent} for all of them
     * @param handler handles each of them
     * @throws IllegalArgumentException for a type the receiver makes no events of, a
     * class of the application for instance: its handler would never be called
     * @see SsfEventContext#events(Class)
     */
    static <T extends SsfEvent> SsfEventHandler forEvents(Class<T> type, SsfTypedEventHandler<T> handler) {
        SsfAssert.notNull(type, "type must not be null");
        SsfAssert.notNull(handler, "handler must not be null");
        SsfAssert.isTrue(SsfEventContext.EVENT_TYPES.stream().anyMatch(type::isAssignableFrom),
                "The receiver makes no events of the type " + type.getName() + ", so a handler for it would never "
                        + "be called; the types are SsfCaepEvent, SsfRiscEvent, SsfScimEvent, SsfStreamEvent and, "
                        + "for an event type without a model, SsfGenericEvent");
        return (eventContext) -> {
            for (T event : eventContext.events(type)) {
                handler.handle(event, eventContext);
            }
        };
    }

}
