package org.easyssf.receiver.event;

import org.easyssf.core.event.SsfEvent;

/**
 * Something an application does when an event arrives, under a name the configuration
 * maps event types to: "this event logs the user out, that one is only logged". An
 * integration brings actions of its own under their names, and an application adds
 * others, or replaces one by an action of the same name.
 *
 * <p>
 * What {@link SsfEventHandler} says about handling at least once holds here as well: an
 * action is idempotent, and one that throws has the SET delivered again.
 */
public interface SsfEventAction {

    /**
     * @return the name the configuration refers to the action by, in lower case with
     * hyphens, {@code require-authentication} for instance
     */
    String name();

    /**
     * Applies the action to one event of a SET.
     * @param event the event, with the accessors of its type
     * @param eventContext the SET the event came in: its subject, issuer and {@code jti},
     * and the issuers its transmitter is responsible for
     */
    void apply(SsfEvent event, SsfEventContext eventContext);

}
