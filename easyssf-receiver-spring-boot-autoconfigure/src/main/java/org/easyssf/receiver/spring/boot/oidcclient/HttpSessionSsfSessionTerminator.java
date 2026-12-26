package org.easyssf.receiver.spring.boot.oidcclient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionAttributeListener;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionIdListener;
import jakarta.servlet.http.HttpSessionListener;

import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifier;
import org.easyssf.receiver.session.SsfSessionTerminator;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.util.Assert;

/**
 * {@link SsfSessionTerminator} for sessions kept by the servlet container. Tracks the
 * live {@link HttpSession HttpSessions} and invalidates those whose authentication
 * matches the subject of an event.
 *
 * <p>
 * Only sees the sessions of the instance it runs in. When sessions are replicated or kept
 * in an external store, provide a {@link SsfSessionTerminator} for that store.
 *
 * <p>
 * An event does not go through all sessions where it need not: the sessions are indexed
 * by the {@code sid} and the {@code sub} of their user, so a subject that names a session
 * or a user by {@code iss_sub} or an opaque identifier only looks at the sessions with
 * that identifier, which the {@link SsfSessionMatcher} then decides about as before.
 * Other subjects, an email address or a SCIM resource for instance, are compared with
 * every session, and so is every subject when the matcher is not the
 * {@link OidcSsfSessionMatcher} itself, as the index knows the rules of that one only.
 *
 * <p>
 * The index follows the security context of a session as it is stored in the session
 * ({@link HttpSessionAttributeListener}), which is what Spring Security does after a
 * login. An authentication that is changed inside the stored context without storing the
 * context again is found by a look at all sessions that an event triggers at most once a
 * minute; until then an event for the new user does not reach that session. As long as no
 * security context was seen being stored at all, where the terminator is not registered
 * as a listener for session attributes, every event goes through all sessions.
 */
public class HttpSessionSsfSessionTerminator
        implements SsfSessionTerminator, HttpSessionListener, HttpSessionIdListener, HttpSessionAttributeListener {

    private static final Duration DEFAULT_REVALIDATION_INTERVAL = Duration.ofMinutes(1);

    private final Map<String, HttpSession> sessions = new ConcurrentHashMap<>();

    /** what the session with an identifier is indexed with */
    private final Map<String, IndexEntry> indexEntries = new ConcurrentHashMap<>();

    /** the identifiers of the sessions by the sid of their user */
    private final Map<String, Set<String>> sessionsBySid = new ConcurrentHashMap<>();

    /** the identifiers of the sessions by the subject of their user */
    private final Map<String, Set<String>> sessionsBySubject = new ConcurrentHashMap<>();

    /**
     * guards changes of the index; a lock rather than synchronized, which pins virtual
     * threads before JDK 24
     */
    private final ReentrantLock indexLock = new ReentrantLock();

    private final SsfSessionMatcher sessionMatcher;

    /** the index holds what the OidcSsfSessionMatcher compares, not what another does */
    private final boolean indexUsable;

    private volatile boolean securityContextSeen;

    private volatile long revalidatedAt = System.nanoTime();

    private Duration revalidationInterval = DEFAULT_REVALIDATION_INTERVAL;

    private String securityContextAttributeName = HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;

    public HttpSessionSsfSessionTerminator(SsfSessionMatcher sessionMatcher) {
        Assert.notNull(sessionMatcher, "sessionMatcher must not be null");
        this.sessionMatcher = sessionMatcher;
        this.indexUsable = sessionMatcher.getClass() == OidcSsfSessionMatcher.class;
    }

    /**
     * Sets the name of the session attribute the {@link SecurityContext} is stored in.
     */
    public void setSecurityContextAttributeName(String securityContextAttributeName) {
        Assert.hasText(securityContextAttributeName, "securityContextAttributeName must not be empty");
        this.securityContextAttributeName = securityContextAttributeName;
    }

    /**
     * @param revalidationInterval how often at most an event looks at all sessions for
     * authentications that changed without the security context being stored again
     */
    void setRevalidationInterval(Duration revalidationInterval) {
        this.revalidationInterval = revalidationInterval;
    }

    /**
     * @return the number of sessions in the index, those with an authentication
     */
    int indexedSessions() {
        return this.indexEntries.size();
    }

    /**
     * @return the number of sessions the terminator knows, with and without
     * authentication
     */
    int trackedSessions() {
        return this.sessions.size();
    }

    @Override
    public void sessionCreated(HttpSessionEvent event) {
        this.sessions.put(event.getSession().getId(), event.getSession());
    }

    @Override
    public void sessionDestroyed(HttpSessionEvent event) {
        String sessionId = event.getSession().getId();
        // under the lock of the index, so that a security context that is told at the
        // same time does not index the session again
        this.indexLock.lock();
        try {
            this.sessions.remove(sessionId);
            removeFromIndex(sessionId);
        }
        finally {
            this.indexLock.unlock();
        }
    }

    @Override
    public void sessionIdChanged(HttpSessionEvent event, String oldSessionId) {
        String sessionId = event.getSession().getId();
        this.indexLock.lock();
        try {
            this.sessions.remove(oldSessionId);
            this.sessions.put(sessionId, event.getSession());
            IndexEntry entry = removeFromIndex(oldSessionId);
            if (entry != null) {
                addToIndex(sessionId, entry);
            }
        }
        finally {
            this.indexLock.unlock();
        }
    }

    @Override
    public void attributeAdded(HttpSessionBindingEvent event) {
        securityContextChanged(event, true);
    }

    @Override
    public void attributeReplaced(HttpSessionBindingEvent event) {
        securityContextChanged(event, true);
    }

    /**
     * A logout, or the servlet container removing the attributes of a session it
     * invalidates, which it does after it told that the session is destroyed. A session
     * the terminator does not know is therefore not taken for one to keep track of. For
     * one it knows, the removal may be told after another request stored a security
     * context again: what counts is what the session has now, not that something was
     * removed.
     */
    @Override
    public void attributeRemoved(HttpSessionBindingEvent event) {
        securityContextChanged(event, false);
    }

    /**
     * @param track whether to keep track of a session the terminator does not know yet,
     * one that was created before it was registered as a listener
     */
    private void securityContextChanged(HttpSessionBindingEvent event, boolean track) {
        if (!this.securityContextAttributeName.equals(event.getName())) {
            return;
        }
        this.securityContextSeen = true;
        index(event.getSession(), track);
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
        int terminated = 0;
        for (HttpSession session : candidates(subject)) {
            try {
                if (belongsTo(subject, session, issuers)) {
                    session.invalidate();
                    terminated++;
                }
            }
            catch (IllegalStateException ex) {
                // the session was invalidated concurrently
            }
        }
        return terminated;
    }

    /**
     * Takes the security context out of the sessions of the subject: the sessions stay,
     * with what else they hold, and their next request finds nobody logged in. Each
     * remembers whose it was ({@link SsfRequiredAuthentication}), so that it goes on for
     * that user only.
     */
    @Override
    public int requireAuthentication(SsfSubject subject, Set<String> issuers) {
        int sessions = 0;
        for (HttpSession session : candidates(subject)) {
            try {
                if (belongsTo(subject, session, issuers)) {
                    Authentication authentication = authentication(session);
                    List<String> names = Collections.list(session.getAttributeNames());
                    names.remove(this.securityContextAttributeName);
                    session.setAttribute(SsfRequiredAuthentication.ATTRIBUTE,
                            SsfRequiredAuthentication.of(authentication, names));
                    // the listener of this attribute takes the session out of the index
                    session.removeAttribute(this.securityContextAttributeName);
                    sessions++;
                }
            }
            catch (IllegalStateException ex) {
                // the session was invalidated concurrently
            }
        }
        return sessions;
    }

    /**
     * The sessions the subject can belong to: those the index has for the identifier of
     * the subject, or all of them where the index does not tell. The matcher decides
     * about each, so the index only has to leave out no session that matches.
     */
    private Collection<HttpSession> candidates(SsfSubject subject) {
        if (!this.indexUsable || !this.securityContextSeen) {
            return this.sessions.values();
        }
        revalidateIndexIfDue();
        // in the order the SsfSubjectClaimsMatcher looks at a subject
        SsfSubjectIdentifier session = subject.session();
        if (session != null) {
            return indexed(this.sessionsBySid, session.value());
        }
        SsfSubjectIdentifier user = subject.userIdentifier();
        if (user != null) {
            // other formats are compared with other claims than the indexed ones
            return (user.isIssSub() || user.isOpaque()) ? indexed(this.sessionsBySubject, user.value())
                    : this.sessions.values();
        }
        String opaqueId = subject.opaqueId();
        if (opaqueId != null) {
            // an opaque identifier does not tell whether it names a session or a user
            Set<HttpSession> either = new LinkedHashSet<>(indexed(this.sessionsBySid, opaqueId));
            either.addAll(indexed(this.sessionsBySubject, opaqueId));
            return either;
        }
        return List.of();
    }

    private List<HttpSession> indexed(Map<String, Set<String>> index, String key) {
        Set<String> sessionIds = (key != null) ? index.get(key) : null;
        if (sessionIds == null) {
            return List.of();
        }
        List<HttpSession> indexed = new ArrayList<>(sessionIds.size());
        for (String sessionId : sessionIds) {
            HttpSession session = this.sessions.get(sessionId);
            if (session != null) {
                indexed.add(session);
            }
        }
        return indexed;
    }

    /**
     * Brings the index in line with the authentication the session has now. The listener
     * calls of two requests of one session may come in another order than the requests
     * changed the session, so the authentication is read here, under the lock: whichever
     * call comes last indexes what the session ends up with.
     * @param track whether to keep track of a session the terminator does not know yet
     */
    private void index(HttpSession session, boolean track) {
        String sessionId = session.getId();
        this.indexLock.lock();
        try {
            removeFromIndex(sessionId);
            Authentication authentication;
            try {
                authentication = authentication(session);
            }
            catch (IllegalStateException ex) {
                // the session is invalidated: it is destroyed or about to be, and not one
                // to keep track of
                return;
            }
            if (track) {
                this.sessions.putIfAbsent(sessionId, session);
            }
            // a session that was destroyed meanwhile is not indexed again
            if (authentication != null && this.sessions.containsKey(sessionId)) {
                addToIndex(sessionId, new IndexEntry(OidcSsfSessionMatcher.sessionId(authentication),
                        OidcSsfSessionMatcher.subject(authentication), authentication));
            }
        }
        finally {
            this.indexLock.unlock();
        }
    }

    private void addToIndex(String sessionId, IndexEntry entry) {
        this.indexLock.lock();
        try {
            this.indexEntries.put(sessionId, entry);
            if (entry.sid() != null) {
                this.sessionsBySid.computeIfAbsent(entry.sid(), (sid) -> ConcurrentHashMap.newKeySet()).add(sessionId);
            }
            if (entry.subject() != null) {
                this.sessionsBySubject.computeIfAbsent(entry.subject(), (subject) -> ConcurrentHashMap.newKeySet())
                    .add(sessionId);
            }
        }
        finally {
            this.indexLock.unlock();
        }
    }

    private IndexEntry removeFromIndex(String sessionId) {
        this.indexLock.lock();
        try {
            IndexEntry entry = this.indexEntries.remove(sessionId);
            if (entry != null) {
                removeFromIndex(this.sessionsBySid, entry.sid(), sessionId);
                removeFromIndex(this.sessionsBySubject, entry.subject(), sessionId);
            }
            return entry;
        }
        finally {
            this.indexLock.unlock();
        }
    }

    private static void removeFromIndex(Map<String, Set<String>> index, String key, String sessionId) {
        Set<String> sessionIds = (key != null) ? index.get(key) : null;
        if (sessionIds != null) {
            sessionIds.remove(sessionId);
            if (sessionIds.isEmpty()) {
                index.remove(key);
            }
        }
    }

    /**
     * Looks at all sessions for an authentication that is not the one the session is
     * indexed with: one that was changed inside the stored security context, which no
     * listener is told about.
     */
    private void revalidateIndexIfDue() {
        long now = System.nanoTime();
        if (now - this.revalidatedAt < this.revalidationInterval.toNanos()) {
            return;
        }
        this.revalidatedAt = now;
        for (HttpSession session : this.sessions.values()) {
            try {
                IndexEntry entry = this.indexEntries.get(session.getId());
                Authentication authentication = authentication(session);
                if ((entry != null) ? entry.authentication() != authentication : authentication != null) {
                    index(session, false);
                }
            }
            catch (IllegalStateException ex) {
                // the session was invalidated concurrently
            }
        }
    }

    private boolean belongsTo(SsfSubject subject, HttpSession session, Set<String> issuers) {
        Authentication authentication = authentication(session);
        if (authentication == null) {
            return false;
        }
        return (issuers != null) ? this.sessionMatcher.matches(subject, authentication, issuers)
                : this.sessionMatcher.matches(subject, authentication);
    }

    private Authentication authentication(HttpSession session) {
        return (session.getAttribute(this.securityContextAttributeName) instanceof SecurityContext securityContext)
                ? securityContext.getAuthentication() : null;
    }

    /**
     * @param authentication the authentication the session was indexed with, by which a
     * changed one is told
     */
    private record IndexEntry(
            String sid,
            String subject,
            Authentication authentication
    ) {
    }

}
