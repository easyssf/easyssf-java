package org.easyssf.receiver.session;

import java.util.Set;

import org.easyssf.core.subject.SsfSubject;

/**
 * Terminates the local sessions of a subject. Implement it if sessions are not kept by
 * the servlet container, for example when using Spring Session.
 */
@FunctionalInterface
public interface SsfSessionTerminator {

    /**
     * Terminates the sessions that belong to the given subject: the session with the
     * subject's session identifier if it has one, otherwise all sessions of its user.
     * @return the number of terminated sessions
     */
    int terminateSessions(SsfSubject subject);

    /**
     * Terminates the sessions that belong to the given subject among those of users of
     * the given issuers, the issuers the transmitter of the event is responsible for
     * ({@link org.easyssf.receiver.event.SsfEventContext#subjectIssuers()}). This is what
     * {@link SsfSessionTerminationEventHandler} calls.
     *
     * <p>
     * The default does not know the issuer of a session and terminates the sessions of
     * the subject whatever their issuer. Override it where sessions of users of several
     * issuers exist, of several identity providers or tenants: a subject that names no
     * issuer, an email address or a session identifier for instance, otherwise ends the
     * sessions of a user of another issuer as well.
     * {@link SsfSubjectClaimsMatcher#matches(SsfSubject, java.util.Map, String, java.util.Map, Set)}
     * matches within issuers.
     * @param subject the subject of the event
     * @param issuers the issuers whose sessions may be terminated
     * @return the number of terminated sessions
     */
    default int terminateSessions(SsfSubject subject, Set<String> issuers) {
        return terminateSessions(subject);
    }

    /**
     * Makes the users of the sessions that belong to the given subject log in again,
     * without ending their sessions: the session with the subject's session identifier if
     * it has one, otherwise all sessions of its user, among those of users of the given
     * issuers. What a session holds besides the login stays, a cart or a form that was
     * begun; the next request finds nobody logged in.
     *
     * <p>
     * The default ends the sessions, which is the safe answer of a terminator that cannot
     * take the login out of a session: nobody stays logged in who should not.
     * @param subject the subject of the event
     * @param issuers the issuers whose sessions may be changed
     * @return the number of sessions whose user has to log in again
     */
    default int requireAuthentication(SsfSubject subject, Set<String> issuers) {
        return terminateSessions(subject, issuers);
    }

}
