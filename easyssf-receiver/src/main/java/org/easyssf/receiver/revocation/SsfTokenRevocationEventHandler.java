package org.easyssf.receiver.revocation;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifier;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.receiver.event.SsfEventContext;
import org.easyssf.receiver.event.SsfEventHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records the session or subject of revocation events (by default CAEP
 * {@code session-revoked}) in the {@link SsfTokenRevocationStore}.
 *
 * <p>
 * A session event (CAEP {@code session-revoked}) that names a session revokes the tokens
 * of that session; if it only names a user, all tokens of that user issued up to the time
 * of the event. A user event (any other, CAEP {@code credential-change} or RISC
 * {@code account-disabled} for instance) is about the user even if its subject names a
 * session as well: it revokes all tokens of the user issued up to the time of the event.
 *
 * <p>
 * Tokens are revoked at the issuer the subject names, else at the transmitter, and only
 * at an issuer the transmitter is responsible for
 * ({@link SsfEventContext#subjectIssuers()}): an event whose subject names another issuer
 * is ignored.
 */
public class SsfTokenRevocationEventHandler implements SsfEventHandler {

    private static final Logger logger = LoggerFactory.getLogger(SsfTokenRevocationEventHandler.class);

    private final SsfTokenRevocationStore revocationStore;

    private final List<String> sessionEventTypes;

    private final List<String> userEventTypes;

    /**
     * @param revocationStore records the revocations
     * @param eventTypes the event types (alias or URI) that revoke tokens. CAEP
     * {@code session-revoked} is taken as a session event, every other as a user event
     */
    public SsfTokenRevocationEventHandler(SsfTokenRevocationStore revocationStore, Collection<String> eventTypes) {
        this(revocationStore, sessionEventTypes(eventTypes, true), sessionEventTypes(eventTypes, false));
    }

    /**
     * @param revocationStore records the revocations
     * @param sessionEventTypes the event types (alias or URI) that revoke the tokens of
     * the session their subject names, or of the user if it names no session
     * @param userEventTypes the event types (alias or URI) that revoke the tokens of the
     * user of their subject, whether or not it names a session
     */
    public SsfTokenRevocationEventHandler(SsfTokenRevocationStore revocationStore, Collection<String> sessionEventTypes,
            Collection<String> userEventTypes) {
        SsfAssert.notNull(revocationStore, "revocationStore must not be null");
        SsfAssert.notNull(sessionEventTypes, "sessionEventTypes must not be null");
        SsfAssert.notNull(userEventTypes, "userEventTypes must not be null");
        this.revocationStore = revocationStore;
        this.sessionEventTypes = sessionEventTypes.stream().map(SsfEventTypes::resolve).toList();
        this.userEventTypes = userEventTypes.stream().map(SsfEventTypes::resolve).toList();
    }

    private static List<String> sessionEventTypes(Collection<String> eventTypes, boolean session) {
        SsfAssert.notNull(eventTypes, "eventTypes must not be null");
        return eventTypes.stream()
            .map(SsfEventTypes::resolve)
            .filter((eventType) -> SsfEventTypes.CAEP_SESSION_REVOKED.equals(eventType) == session)
            .toList();
    }

    @Override
    public void handle(SsfEventContext eventContext) {
        for (String eventType : this.sessionEventTypes) {
            if (eventContext.hasEvent(eventType)) {
                revoke(eventContext, eventType, eventContext.subjectFor(eventType));
            }
        }
        for (String eventType : this.userEventTypes) {
            if (eventContext.hasEvent(eventType)) {
                SsfSubject subject = eventContext.subjectFor(eventType);
                // widened to the user where the subject tells one; a subject that only
                // names a session still revokes that
                revoke(eventContext, eventType,
                        (subject.withoutSession().subject() != null) ? subject.withoutSession() : subject);
            }
        }
    }

    private void revoke(SsfEventContext eventContext, String eventType, SsfSubject subject) {
        Instant revokedAt = eventContext.eventTimestamp(eventType);
        String alias = SsfEventTypes.aliasOf(eventType);
        String transmitter = eventContext.eventToken().iss();
        if (subject.sessionId() != null) {
            String issuer = (subject.session().issuer() != null) ? subject.session().issuer()
                    : issuerOf(subject.user(), transmitter);
            if (!isSubjectIssuer(eventContext, alias, issuer)) {
                return;
            }
            this.revocationStore.revokeSession(issuer, subject.sessionId());
            logger.info(alias + ": revoked access tokens of session " + subject.sessionId() + " at " + issuer);
        }
        else if (subject.subject() != null) {
            String issuer = issuerOf(subject.userIdentifier(), transmitter);
            if (!isSubjectIssuer(eventContext, alias, issuer)) {
                return;
            }
            this.revocationStore.revokeSubject(issuer, subject.subject(), revokedAt);
            logger.info(alias + ": revoked access tokens of subject " + subject.subject() + " at " + issuer);
        }
        else if (subject.opaqueId() != null) {
            // an opaque identifier does not tell whether it names a session or a user
            this.revocationStore.revokeSession(transmitter, subject.opaqueId());
            this.revocationStore.revokeSubject(transmitter, subject.opaqueId(), revokedAt);
            logger.info(alias + ": revoked access tokens of session or subject " + subject.opaqueId() + " at "
                    + transmitter);
        }
        else {
            logger.warn(alias + " event of SET " + eventContext.eventToken().jti()
                    + " has no subject that identifies a session or user by sid or sub, no tokens were revoked");
        }
    }

    /**
     * Whether the transmitter of the event may revoke tokens of the given issuer: its
     * own, or one it was given besides ({@link SsfEventContext#subjectIssuers()}). The
     * signature of a SET proves who sent it, not that the sender is responsible for the
     * subject.
     */
    private static boolean isSubjectIssuer(SsfEventContext eventContext, String alias, String issuer) {
        if (eventContext.subjectIssuers().contains(issuer)) {
            return true;
        }
        logger.warn(alias + " event of SET " + eventContext.eventToken().jti() + " names a subject of " + issuer
                + ", which the transmitter " + eventContext.eventToken().iss()
                + " is not responsible for, no tokens were revoked");
        return false;
    }

    /**
     * The issuer of the tokens an identifier refers to: the one of an {@code iss_sub}
     * identifier, else the transmitter that sent the event. For a session, the issuer of
     * the user it belongs to counts as well.
     */
    private static String issuerOf(SsfSubjectIdentifier identifier, String transmitter) {
        return (identifier != null && identifier.issuer() != null) ? identifier.issuer() : transmitter;
    }

}
