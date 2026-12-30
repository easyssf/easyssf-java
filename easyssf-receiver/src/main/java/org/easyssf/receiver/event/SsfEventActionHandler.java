package org.easyssf.receiver.event;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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

    /**
     * Reads what a configuration maps event types to, for an integration that has such a
     * map in its properties: the event types by their URI and the names of the actions as
     * actions have them, in lower case with hyphens ({@code LOGOUT_USER} is
     * {@code logout-user}). An event type is named by its URI or alias, and an alias is
     * found whatever its case is, as a configuration does not always keep it, an
     * environment variable for instance ({@link SsfEventTypes#resolveName(String)}).
     * Where two entries name one event type, the one in another case than the alias is
     * written in goes before the one that writes it as it is, a default for instance, and
     * otherwise the later one. An entry without an action is left out.
     * @param configured the name of an action by event type, as the configuration has
     * them
     * @return the name of the action of each event type URI, in the order of the
     * configuration; an action that does nothing, {@code ignore} in the Spring Boot
     * starter, is an entry like any other, for the integration to take out
     * @throws UnknownEventTypeException if a key is no event type, neither a URI nor an
     * alias, so that a mapping for nothing is noticed
     */
    public static Map<String, String> resolveActionNames(Map<String, String> configured) {
        SsfAssert.notNull(configured, "configured must not be null");
        Map<String, String> resolved = new LinkedHashMap<>();
        // what is written in another case came from where the case is not kept, the
        // environment, which is to win over a file and over the defaults. An event type
        // keeps the place of its first entry, whichever entry says what it does
        Set<String> inAnotherCase = new HashSet<>();
        configured.forEach((eventType, action) -> {
            String uri = SsfEventTypes.resolveName(eventType);
            if (uri == null) {
                throw new UnknownEventTypeException(eventType, action);
            }
            if (action == null || action.isBlank()) {
                return;
            }
            boolean asWritten = uri.equals(SsfEventTypes.resolve(eventType));
            if (asWritten && inAnotherCase.contains(uri)) {
                return;
            }
            if (!asWritten) {
                inAnotherCase.add(uri);
            }
            resolved.put(uri, action.strip().toLowerCase(Locale.ROOT).replace('_', '-'));
        });
        return resolved;
    }

    /**
     * A configuration maps something to an action that is no event type. It names the
     * entry, so that an integration can say which of its properties is wrong.
     */
    public static final class UnknownEventTypeException extends IllegalArgumentException {

        private static final long serialVersionUID = 1L;

        private final String eventType;

        private final String action;

        UnknownEventTypeException(String eventType, String action) {
            super("'" + eventType + "' is no event type: neither the URI of one nor an alias");
            this.eventType = eventType;
            this.action = action;
        }

        /**
         * @return the key of the entry, as the configuration has it
         */
        public String eventType() {
            return this.eventType;
        }

        /**
         * @return the action the entry maps it to, as the configuration has it
         */
        public String action() {
            return this.action;
        }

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
