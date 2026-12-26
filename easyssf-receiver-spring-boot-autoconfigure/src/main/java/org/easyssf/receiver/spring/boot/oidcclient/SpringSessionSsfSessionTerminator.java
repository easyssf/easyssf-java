package org.easyssf.receiver.spring.boot.oidcclient;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.receiver.session.SsfSessionTerminator;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.util.Assert;

/**
 * {@link SsfSessionTerminator} for sessions kept by Spring Session in a store all
 * instances of the application share: an event that reaches one instance ends the
 * sessions of its subject whichever instance they were created on.
 *
 * <p>
 * The stores of Spring Session index their sessions by principal name and by nothing
 * else, so the sessions of a subject are looked up by the principal names the
 * {@link SsfPrincipalNameResolver} has for it, by default the {@code sub} of its user,
 * and the {@link SsfSessionMatcher} then decides about each of them as it does for the
 * sessions of the servlet container. A subject that names a session and its user, as the
 * events of Keycloak do, ends that session only.
 *
 * <p>
 * A subject without a principal name ends no session: an email address, a phone number,
 * or a session without its user, unless the resolver of the application has a name for
 * them. The store is never gone through as a whole.
 *
 * @param <S> the type of the sessions of the store
 */
public class SpringSessionSsfSessionTerminator<S extends Session> implements SsfSessionTerminator {

    private static final Log logger = LogFactory.getLog(SpringSessionSsfSessionTerminator.class);

    private final FindByIndexNameSessionRepository<S> sessions;

    private final SsfSessionMatcher sessionMatcher;

    private final SsfPrincipalNameResolver principalNameResolver;

    private String securityContextAttributeName = HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;

    public SpringSessionSsfSessionTerminator(FindByIndexNameSessionRepository<S> sessions,
            SsfSessionMatcher sessionMatcher, SsfPrincipalNameResolver principalNameResolver) {
        Assert.notNull(sessions, "sessions must not be null");
        Assert.notNull(sessionMatcher, "sessionMatcher must not be null");
        Assert.notNull(principalNameResolver, "principalNameResolver must not be null");
        this.sessions = sessions;
        this.sessionMatcher = sessionMatcher;
        this.principalNameResolver = principalNameResolver;
    }

    /**
     * Sets the name of the session attribute the {@link SecurityContext} is stored in.
     */
    public void setSecurityContextAttributeName(String securityContextAttributeName) {
        Assert.hasText(securityContextAttributeName, "securityContextAttributeName must not be empty");
        this.securityContextAttributeName = securityContextAttributeName;
    }

    /**
     * Terminates the sessions of the subject whatever the issuer of their user. Events
     * terminate sessions through {@link #terminateSessions(SsfSubject, Set)}.
     */
    @Override
    public int terminateSessions(SsfSubject subject) {
        return terminateSessions(subject, null);
    }

    @Override
    public int terminateSessions(SsfSubject subject, Set<String> issuers) {
        return forSessionsOf(subject, issuers, (sessionId, session) -> this.sessions.deleteById(sessionId));
    }

    /**
     * Takes the security context out of the sessions of the subject and stores them: the
     * sessions stay, with what else they hold, and their next request finds nobody logged
     * in, on whichever instance it arrives.
     */
    @Override
    public int requireAuthentication(SsfSubject subject, Set<String> issuers) {
        return forSessionsOf(subject, issuers, (sessionId, session) -> {
            // remembered in the session, so that it goes on for this user only
            if (session.getAttribute(this.securityContextAttributeName) instanceof SecurityContext securityContext
                    && securityContext.getAuthentication() != null) {
                Set<String> names = new LinkedHashSet<>(session.getAttributeNames());
                names.remove(this.securityContextAttributeName);
                names.remove(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME);
                session.setAttribute(SsfRequiredAuthentication.ATTRIBUTE,
                        SsfRequiredAuthentication.of(securityContext.getAuthentication(), names));
            }
            session.removeAttribute(this.securityContextAttributeName);
            // the name the repository finds the session by goes with the login
            session.removeAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME);
            this.sessions.save(session);
        });
    }

    private int forSessionsOf(SsfSubject subject, Set<String> issuers, BiConsumer<String, S> action) {
        Collection<String> principalNames = this.principalNameResolver.principalNames(subject);
        if (principalNames == null || principalNames.isEmpty()) {
            logger.warn("The subject of the event does not name its user in a way the sessions can be looked up "
                    + "by: no sessions were terminated. A SsfPrincipalNameResolver can tell the principal name of "
                    + "such a subject.");
            return 0;
        }
        // a session found under two names is handled once
        Set<String> handled = new LinkedHashSet<>();
        for (String principalName : principalNames) {
            Map<String, S> found = this.sessions.findByPrincipalName(principalName);
            for (Map.Entry<String, S> session : found.entrySet()) {
                if (!handled.contains(session.getKey()) && belongsTo(subject, session.getValue(), issuers)) {
                    action.accept(session.getKey(), session.getValue());
                    handled.add(session.getKey());
                }
            }
        }
        return handled.size();
    }

    /**
     * Decides whether a session that was found under a principal name of the subject is
     * to be terminated: by default if the {@link SsfSessionMatcher} matches the subject
     * with the authentication of the security context stored in the session. A session
     * without security context or authentication does not belong to the subject.
     *
     * <p>
     * Override it for sessions that keep the authentication in another way than Spring
     * Security does, or to spare sessions by a rule of the application. The session store
     * has no index but the principal name, so this is where the issuer of a session and
     * the session an event names are told apart: an implementation that does not call the
     * matcher has to do both.
     * @param subject the subject of the event
     * @param session a session of the store
     * @param issuers the issuers the transmitter of the event is responsible for,
     * {@code null} to match whatever the issuer
     * @return whether the session belongs to the subject
     */
    protected boolean belongsTo(SsfSubject subject, S session, Set<String> issuers) {
        Object attribute = session.getAttribute(this.securityContextAttributeName);
        if (!(attribute instanceof SecurityContext securityContext)) {
            return false;
        }
        Authentication authentication = securityContext.getAuthentication();
        if (authentication == null) {
            return false;
        }
        return (issuers != null) ? this.sessionMatcher.matches(subject, authentication, issuers)
                : this.sessionMatcher.matches(subject, authentication);
    }

}
