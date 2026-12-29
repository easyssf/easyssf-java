package org.easyssf.receiver.event;

import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logs an event with its subject and does nothing else itself: the action {@code log}, to
 * see what a transmitter sends before acting on it. It applies in any application, one
 * that has no sessions as well, a resource server for instance. Other handlers still see
 * the event: a resource server revokes tokens on a session revoked event whatever this
 * action is mapped to. A subclass says what is logged of a subject with
 * {@link #describe(SsfSubject)}, to leave out an identifier that is not to reach a log
 * for instance.
 */
public class SsfLoggingEventAction implements SsfEventAction {

    /**
     * The name of the action in a configuration.
     */
    public static final String NAME = "log";

    private static final Logger logger = LoggerFactory.getLogger(SsfLoggingEventAction.class);

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void apply(SsfEvent event, SsfEventContext eventContext) {
        logger.info(SsfEventTypes.aliasOf(event.eventType()) + " event of SET " + eventContext.eventToken().jti()
                + " about " + describe(eventContext.subjectFor(event.eventType())) + ": logged by the action '" + NAME
                + "'");
    }

    /**
     * What the log says of the subject of an event: its session, else its user, else its
     * opaque id.
     * @param subject the subject of the event, {@code null} if the SET names none
     * @return the text that follows "about" in the log message
     */
    protected String describe(SsfSubject subject) {
        if (subject == null) {
            return "no subject";
        }
        if (subject.sessionId() != null) {
            return "session " + subject.sessionId();
        }
        SsfSubjectIdentifier user = subject.userIdentifier();
        if (user != null) {
            return "user " + ((user.value() != null) ? user.value() : user.format());
        }
        return "session or subject " + subject.opaqueId();
    }

}
