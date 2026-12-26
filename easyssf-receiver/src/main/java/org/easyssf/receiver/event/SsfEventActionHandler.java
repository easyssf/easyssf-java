package org.easyssf.receiver.event;

import java.util.LinkedHashMap;
import java.util.Map;

import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;

/**
 * Applies to every event of a SET the {@link SsfEventAction action} its type is mapped
 * to; an event of a type without an action is left to the other handlers.
 */
public class SsfEventActionHandler implements SsfEventHandler {

    private final Map<String, SsfEventAction> actions;

    /**
     * @param actions the action of each event type (alias or URI)
     */
    public SsfEventActionHandler(Map<String, ? extends SsfEventAction> actions) {
        SsfAssert.notNull(actions, "actions must not be null");
        Map<String, SsfEventAction> resolved = new LinkedHashMap<>();
        actions.forEach((eventType, action) -> {
            SsfAssert.notNull(action, "the action of " + eventType + " must not be null");
            resolved.put(SsfEventTypes.resolve(eventType), action);
        });
        this.actions = Map.copyOf(resolved);
    }

    @Override
    public void handle(SsfEventContext eventContext) {
        for (SsfEvent event : eventContext.events()) {
            SsfEventAction action = this.actions.get(event.eventType());
            if (action != null) {
                action.apply(event, eventContext);
            }
        }
    }

}
