package org.easyssf.receiver.session;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifier;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.receiver.event.SsfEventContext;
import org.easyssf.receiver.event.SsfEventHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Terminates local sessions in reaction to security events.
 *
 * <p>
 * Session events (by default CAEP {@code session-revoked}) terminate the session named by
 * the event, or all sessions of its user if it names no session. User events (by default
 * CAEP {@code credential-change}) always terminate all sessions of the user.
 *
 * <p>
 * Only sessions of users of the issuers the transmitter is responsible for are terminated
 * ({@link SsfEventContext#subjectIssuers()}): an event whose subject names another issuer
 * is ignored, and the {@link SsfSessionTerminator} is given the issuers for the subjects
 * that name none.
 */
public class SsfSessionTerminationEventHandler implements SsfEventHandler {

    private static final Logger logger = LoggerFactory.getLogger(SsfSessionTerminationEventHandler.class);

    private final SsfSessionTerminator sessionTerminator;

    private final List<String> sessionEventTypes;

    private final List<String> userEventTypes;

    private final List<String> reauthenticationEventTypes;

    private final List<String> loggedEventTypes;

    /**
     * @param sessionTerminator terminates the sessions
     * @param sessionEventTypes the event types (alias or URI) that terminate the sessions
     * of their subject
     * @param userEventTypes the event types (alias or URI) that terminate all sessions of
     * their subject's user
     */
    public SsfSessionTerminationEventHandler(SsfSessionTerminator sessionTerminator,
            Collection<String> sessionEventTypes, Collection<String> userEventTypes) {
        this(builder(sessionTerminator).sessionEventTypes(sessionEventTypes).userEventTypes(userEventTypes));
    }

    /**
     * For a subclass:
     * {@code new MyHandler(SsfSessionTerminationEventHandler.builder(terminator)...)}.
     */
    protected SsfSessionTerminationEventHandler(Builder builder) {
        this.sessionTerminator = builder.sessionTerminator;
        this.sessionEventTypes = builder.sessionEventTypes;
        this.userEventTypes = builder.userEventTypes;
        this.reauthenticationEventTypes = builder.reauthenticationEventTypes;
        this.loggedEventTypes = builder.loggedEventTypes;
    }

    /**
     * @param sessionTerminator ends sessions, and takes the login out of them
     */
    public static Builder builder(SsfSessionTerminator sessionTerminator) {
        SsfAssert.notNull(sessionTerminator, "sessionTerminator must not be null");
        return new Builder(sessionTerminator);
    }

    @Override
    public void handle(SsfEventContext eventContext) {
        for (String eventType : this.sessionEventTypes) {
            // an event type of both lists ends the session it names and the sessions
            // of the user, both below
            if (!this.userEventTypes.contains(eventType) && eventContext.hasEvent(eventType)) {
                terminate(eventContext, eventType, eventContext.subjectFor(eventType));
            }
        }
        for (String eventType : this.userEventTypes) {
            if (eventContext.hasEvent(eventType)) {
                SsfSubject subject = eventContext.subjectFor(eventType);
                // the session the event names first, by itself: it is ended whether or
                // not the receiver finds the user of the event in it, and it is all
                // there is to end for an event that names no user
                if (subject.session() != null) {
                    terminate(eventContext, eventType, subject);
                }
                if (subject.hasUser() || subject.session() == null) {
                    terminate(eventContext, eventType, subject.withoutSession());
                }
            }
        }
        for (String eventType : this.reauthenticationEventTypes) {
            if (eventContext.hasEvent(eventType)) {
                apply(eventContext, eventType, eventContext.subjectFor(eventType), true);
            }
        }
        for (String eventType : this.loggedEventTypes) {
            if (eventContext.hasEvent(eventType)) {
                logger.info(SsfEventTypes.aliasOf(eventType) + " event of SET " + eventContext.eventToken().jti()
                        + " about " + describe(eventContext.subjectFor(eventType)) + ": logged, no session was ended");
            }
        }
    }

    private void terminate(SsfEventContext eventContext, String eventType, SsfSubject subject) {
        apply(eventContext, eventType, subject, false);
    }

    private void apply(SsfEventContext eventContext, String eventType, SsfSubject subject, boolean reauthenticate) {
        String alias = SsfEventTypes.aliasOf(eventType);
        if (subject.isEmpty()) {
            logger.warn(alias + " event of SET " + eventContext.eventToken().jti()
                    + " has no subject that identifies a session or user, no sessions were terminated");
            return;
        }
        Set<String> issuers = eventContext.subjectIssuers();
        String issuer = issuerOf(subject);
        if (issuer != null && !issuers.contains(issuer)) {
            // the signature of the SET proves who sent it, not that the sender is
            // responsible for the subject
            logger.warn(alias + " event of SET " + eventContext.eventToken().jti() + " names a subject of " + issuer
                    + ", which the transmitter " + eventContext.eventToken().iss()
                    + " is not responsible for, no sessions were terminated");
            return;
        }
        if (reauthenticate) {
            int sessions = this.sessionTerminator.requireAuthentication(subject, issuers);
            logger.info(alias + ": " + sessions + " session(s) of " + describe(subject) + " have to log in again");
            return;
        }
        int terminated = this.sessionTerminator.terminateSessions(subject, issuers);
        logger.info(alias + ": terminated " + terminated + " session(s) of " + describe(subject));
    }

    /**
     * The issuer the subject names: the one of its session or, as a session belongs to
     * its user, of the user.
     */
    private static String issuerOf(SsfSubject subject) {
        SsfSubjectIdentifier session = subject.session();
        if (session != null && session.issuer() != null) {
            return session.issuer();
        }
        return subject.issuer();
    }

    private static String describe(SsfSubject subject) {
        if (subject.sessionId() != null) {
            return "session " + subject.sessionId();
        }
        SsfSubjectIdentifier user = subject.userIdentifier();
        if (user != null) {
            return "user " + ((user.value() != null) ? user.value() : user.format());
        }
        return "session or subject " + subject.opaqueId();
    }

    /**
     * Builds a {@link SsfSessionTerminationEventHandler}: which event types do what to
     * the sessions. An event type is an alias or a URI; a type that is named for nothing
     * does nothing.
     */
    public static final class Builder {

        private final SsfSessionTerminator sessionTerminator;

        private List<String> sessionEventTypes = List.of();

        private List<String> userEventTypes = List.of();

        private List<String> reauthenticationEventTypes = List.of();

        private List<String> loggedEventTypes = List.of();

        private Builder(SsfSessionTerminator sessionTerminator) {
            this.sessionTerminator = sessionTerminator;
        }

        /**
         * @param sessionEventTypes the event types that end the session their subject
         * names, or all sessions of its user if it names none
         */
        public Builder sessionEventTypes(Collection<String> sessionEventTypes) {
            this.sessionEventTypes = resolve(sessionEventTypes, "sessionEventTypes");
            return this;
        }

        /**
         * @param userEventTypes the event types that end all sessions of the user their
         * subject names
         */
        public Builder userEventTypes(Collection<String> userEventTypes) {
            this.userEventTypes = resolve(userEventTypes, "userEventTypes");
            return this;
        }

        /**
         * @param reauthenticationEventTypes the event types that make the user of the
         * session their subject names log in again, or of all sessions of its user if it
         * names none, without ending the sessions
         * @see SsfSessionTerminator#requireAuthentication(SsfSubject, Set)
         */
        public Builder reauthenticationEventTypes(Collection<String> reauthenticationEventTypes) {
            this.reauthenticationEventTypes = resolve(reauthenticationEventTypes, "reauthenticationEventTypes");
            return this;
        }

        /**
         * @param loggedEventTypes the event types that are logged with their subject and
         * change nothing: to see what a transmitter sends before acting on it
         */
        public Builder loggedEventTypes(Collection<String> loggedEventTypes) {
            this.loggedEventTypes = resolve(loggedEventTypes, "loggedEventTypes");
            return this;
        }

        public SsfSessionTerminationEventHandler build() {
            return new SsfSessionTerminationEventHandler(this);
        }

        private static List<String> resolve(Collection<String> eventTypes, String name) {
            SsfAssert.notNull(eventTypes, name + " must not be null");
            return eventTypes.stream().map(SsfEventTypes::resolve).toList();
        }

    }

}
