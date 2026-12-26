package org.easyssf.receiver.spring.boot.oidcclient;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionEvent;

import org.easyssf.core.subject.SsfSubject;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.aliases;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.complex;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.email;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.issSub;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.scim;

/**
 * The sessions an event terminates, with the index of the terminator and without: the
 * index must never leave out a session that going through all sessions finds.
 */
class HttpSessionSsfSessionTerminatorTests {

    private static final String KEY = HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;

    private static final String IDP = "https://idp.example";

    private static final String OTHER = "https://other.example";

    private final HttpSessionSsfSessionTerminator terminator = new HttpSessionSsfSessionTerminator(
            new OidcSsfSessionMatcher());

    @Test
    void sessionOfAnotherUserThanTheOneItWasIndexedWithIsNotTerminatedForTheFormerUser() {
        MockHttpSession session = session(this.terminator);
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));
        // the security context is stored again, as Spring Security does for a new login
        login(this.terminator, session, oidc(IDP, "bob", "sid-2"));

        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isZero();
        assertThat(this.terminator.terminateSessions(SsfSubject.from(Map.of("session", opaque("sid-1"))), Set.of(IDP)))
            .isZero();
        assertThat(session.isInvalid()).isFalse();
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "bob")), Set.of(IDP))).isEqualTo(1);
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void sessionOfAnotherUserKeepsItsLoginWhenOneHasToLogInAgain() {
        MockHttpSession alice = session(this.terminator);
        MockHttpSession bob = session(this.terminator);
        login(this.terminator, alice, oidc(IDP, "alice", "sid-1"));
        login(this.terminator, bob, oidc(IDP, "bob", "sid-2"));

        assertThat(this.terminator.requireAuthentication(SsfSubject.from(issSub(IDP, "alice")), Set.of(OTHER)))
            .isZero();
        assertThat(this.terminator.requireAuthentication(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP)))
            .isEqualTo(1);
        assertThat(bob.getAttribute(KEY)).isNotNull();
        assertThat(alice.getAttribute(KEY)).isNull();
    }

    @Test
    void sessionWhoseUserHasToLogInAgainStaysWithWhatElseItHolds() {
        MockHttpSession session = session(this.terminator);
        session.setAttribute("cart", "3 items");
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));

        assertThat(
                this.terminator.requireAuthentication(SsfSubject.from(Map.of("session", opaque("sid-1"))), Set.of(IDP)))
            .isEqualTo(1);
        // nobody is logged in, and the session is the one it was
        assertThat(session.isInvalid()).isFalse();
        assertThat(session.getAttribute(KEY)).isNull();
        assertThat(session.getAttribute("cart")).isEqualTo("3 items");
        // what the servlet container tells of the attribute that was removed
        this.terminator.attributeRemoved(new HttpSessionBindingEvent(session, KEY));
        assertThat(this.terminator.indexedSessions()).isZero();
        // a second event finds no login to take away, and nothing to end
        assertThat(this.terminator.requireAuthentication(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isZero();
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isZero();
    }

    @Test
    void sessionThatLoggedOutIsNotTerminated() {
        MockHttpSession session = session(this.terminator);
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));
        session.removeAttribute(KEY);
        this.terminator.attributeRemoved(new HttpSessionBindingEvent(session, KEY));

        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isZero();
        assertThat(this.terminator.indexedSessions()).isZero();
    }

    @Test
    void sessionOfAnotherIssuerWithTheSameIdentifiersIsNotTerminated() {
        MockHttpSession here = session(this.terminator);
        MockHttpSession there = session(this.terminator);
        login(this.terminator, here, oidc(IDP, "alice", "sid-1"));
        login(this.terminator, there, oidc(OTHER, "alice", "sid-1"));

        assertThat(this.terminator.terminateSessions(SsfSubject.from(opaque("sid-1")), Set.of(IDP))).isEqualTo(1);
        assertThat(here.isInvalid()).isTrue();
        assertThat(there.isInvalid()).isFalse();
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isZero();
    }

    @Test
    void authenticationChangedInsideTheStoredContextIsFoundWithTheNextLookAtAllSessions() {
        MockHttpSession session = session(this.terminator);
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));
        // not how Spring Security does it: no listener is told
        ((SecurityContext) session.getAttribute(KEY)).setAuthentication(oidc(IDP, "bob", "sid-2"));

        // the limit of the index: within the interval the session is known as alice's
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "bob")), Set.of(IDP))).isZero();
        // and never terminated as hers, the matcher decides with the authentication it
        // has now
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isZero();

        this.terminator.setRevalidationInterval(Duration.ZERO);
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "bob")), Set.of(IDP))).isEqualTo(1);
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void sessionIsFoundUnderItsNewIdentifier() {
        MockHttpSession session = session(this.terminator);
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));
        String oldId = session.changeSessionId();
        this.terminator.sessionIdChanged(new HttpSessionEvent(session), oldId);

        assertThat(this.terminator.indexedSessions()).isEqualTo(1);
        assertThat(this.terminator.terminateSessions(SsfSubject.from(Map.of("session", opaque("sid-1"))), Set.of(IDP)))
            .isEqualTo(1);
    }

    @Test
    void destroyedSessionLeavesTheIndex() {
        MockHttpSession session = session(this.terminator);
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));
        assertThat(this.terminator.indexedSessions()).isEqualTo(1);
        this.terminator.sessionDestroyed(new HttpSessionEvent(session));

        assertThat(this.terminator.indexedSessions()).isZero();
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isZero();
    }

    @Test
    void sessionWhoseAttributesAreRemovedAfterItWasDestroyedIsNotTakenForANewOne() {
        MockHttpSession session = session(this.terminator);
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));
        // the order of a servlet container that invalidates a session
        this.terminator.sessionDestroyed(new HttpSessionEvent(session));
        session.invalidate();
        this.terminator.attributeRemoved(new HttpSessionBindingEvent(session, KEY));

        assertThat(this.terminator.trackedSessions()).isZero();
        assertThat(this.terminator.indexedSessions()).isZero();
    }

    /**
     * Two requests of one session: one logs out, the other logs a user in, and the
     * listener is told about the logout last. What counts is what the session has then.
     */
    @Test
    void removalOfASecurityContextThatIsToldAfterANewOneWasStoredKeepsTheNewOneIndexed() {
        MockHttpSession session = session(this.terminator);
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));
        session.removeAttribute(KEY);
        // the other request, before the listener hears of the removal
        session.setAttribute(KEY, new SecurityContextImpl(oidc(IDP, "bob", "sid-2")));
        this.terminator.attributeAdded(new HttpSessionBindingEvent(session, KEY));
        this.terminator.attributeRemoved(new HttpSessionBindingEvent(session, KEY));

        assertThat(this.terminator.indexedSessions()).isEqualTo(1);
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isZero();
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "bob")), Set.of(IDP))).isEqualTo(1);
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void securityContextThatIsToldAfterTheSessionWasDestroyedIsNotTakenForANewSession() {
        MockHttpSession session = session(this.terminator);
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));
        this.terminator.sessionDestroyed(new HttpSessionEvent(session));
        session.invalidate();
        // a request that stored a security context while the session was invalidated
        this.terminator.attributeReplaced(new HttpSessionBindingEvent(session, KEY));
        this.terminator.attributeAdded(new HttpSessionBindingEvent(session, KEY));

        assertThat(this.terminator.trackedSessions()).isZero();
        assertThat(this.terminator.indexedSessions()).isZero();
    }

    /**
     * Requests of one session that store a security context at the same time: the index
     * ends up with the authentication the session ends up with, whichever listener call
     * comes last.
     */
    @Test
    void indexFollowsTheSecurityContextOfASessionThatIsStoredConcurrently() throws Exception {
        Authentication alice = oidc(IDP, "alice", "sid-1");
        Authentication bob = oidc(IDP, "bob", "sid-2");
        ExecutorService requests = Executors.newFixedThreadPool(4);
        try {
            for (int round = 0; round < 300; round++) {
                MockHttpSession session = session(this.terminator);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<?>> stored = new ArrayList<>();
                for (Authentication authentication : List.of(alice, bob, alice, bob)) {
                    stored.add(requests.submit(() -> {
                        start.await();
                        session.setAttribute(KEY, new SecurityContextImpl(authentication));
                        this.terminator.attributeReplaced(new HttpSessionBindingEvent(session, KEY));
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> each : stored) {
                    each.get(10, TimeUnit.SECONDS);
                }
                String user = ((SecurityContext) session.getAttribute(KEY)).getAuthentication().getName();
                assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, user)), Set.of(IDP)))
                    .as("round " + round + ", the session of " + user)
                    .isEqualTo(1);
                this.terminator.sessionDestroyed(new HttpSessionEvent(session));
            }
        }
        finally {
            requests.shutdownNow();
        }
    }

    @Test
    void sessionCreatedBeforeTheListenerWasRegisteredIsIndexedOnceItsUserLogsIn() {
        MockHttpSession session = new MockHttpSession();
        login(this.terminator, session, oidc(IDP, "alice", "sid-1"));
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isEqualTo(1);
    }

    @Test
    void matcherOfTheApplicationIsAskedAboutEverySession() {
        // by a rule the index knows nothing of: every session of the issuer
        SsfSessionMatcher everySession = (subject, authentication) -> true;
        HttpSessionSsfSessionTerminator terminator = new HttpSessionSsfSessionTerminator(everySession);
        login(terminator, session(terminator), oidc(IDP, "alice", "sid-1"));
        login(terminator, session(terminator), oidc(IDP, "bob", "sid-2"));
        login(terminator, session(terminator), oidc(OTHER, "carol", "sid-3"));

        assertThat(terminator.terminateSessions(SsfSubject.from(issSub(IDP, "nobody")), Set.of(IDP))).isEqualTo(2);
    }

    /**
     * Every kind of subject against sessions that share identifiers across users and
     * issuers: with the index, the terminator finds what it finds going through all
     * sessions, which it does as long as it was told about no security context.
     */
    @Test
    void indexFindsTheSessionsThatGoingThroughAllSessionsFinds() {
        Map<String, Map<String, Object>> subjects = new LinkedHashMap<>();
        subjects.put("session of a user", complex(issSub(IDP, "alice"), opaque("sid-1")));
        subjects.put("session of a user elsewhere", complex(issSub(OTHER, "alice"), opaque("sid-1")));
        subjects.put("session alone", Map.of("session", opaque("sid-2")));
        subjects.put("session with an issuer", Map.of("session", issSub(OTHER, "sid-1")));
        subjects.put("all sessions of a user", complex(issSub(IDP, "alice"), opaque("ALL")));
        subjects.put("user", issSub(IDP, "alice"));
        subjects.put("user elsewhere", issSub(OTHER, "alice"));
        subjects.put("user without sessions", issSub(IDP, "nobody"));
        subjects.put("opaque user", Map.of("user", opaque("alice")));
        subjects.put("opaque that is a sid", opaque("sid-2"));
        subjects.put("opaque that is a sub", opaque("bob"));
        subjects.put("opaque that is both", opaque("carol"));
        subjects.put("user by name", issSub(IDP, "dave"));
        subjects.put("opaque by name", opaque("dave"));
        subjects.put("email", email("ALICE@example.com"));
        subjects.put("scim", scim("/Users/2b2f880a", "bob"));
        subjects.put("aliases", aliases(List.of(email("nobody@example.com"), issSub(IDP, "bob"))));
        subjects.put("user with a session it does not have", complex(issSub(IDP, "bob"), opaque("sid-1")));
        subjects.put("none", Map.of());
        List<Set<String>> issuerSets = new ArrayList<>();
        issuerSets.add(null);
        issuerSets.add(Set.of(IDP));
        issuerSets.add(Set.of(IDP, OTHER));
        issuerSets.add(Set.of("https://third.example"));

        int terminated = 0;
        for (Map.Entry<String, Map<String, Object>> subject : subjects.entrySet()) {
            for (Set<String> issuers : issuerSets) {
                Set<String> scanned = terminated(SsfSubject.from(subject.getValue()), issuers, false);
                Set<String> indexed = terminated(SsfSubject.from(subject.getValue()), issuers, true);
                assertThat(indexed).as(subject.getKey() + " within " + issuers).isEqualTo(scanned);
                terminated += scanned.size();
            }
        }
        // the comparison compares something
        assertThat(terminated).isGreaterThan(30);
    }

    /**
     * @return the names of the sessions an event with the subject terminates
     */
    private static Set<String> terminated(SsfSubject subject, Set<String> issuers, boolean indexed) {
        HttpSessionSsfSessionTerminator terminator = new HttpSessionSsfSessionTerminator(new OidcSsfSessionMatcher());
        Map<String, Authentication> logins = new LinkedHashMap<>();
        logins.put("alice", oidc(IDP, "alice", "sid-1"));
        logins.put("alice, second session", oidc(IDP, "alice", "sid-2"));
        logins.put("alice elsewhere, same sid", oidc(OTHER, "alice", "sid-1"));
        logins.put("bob", oidc(IDP, "bob", "sid-3"));
        logins.put("bob elsewhere", oidc(OTHER, "bob", "sid-2"));
        logins.put("carol", oidc(IDP, "carol", "sid-4"));
        logins.put("session named like carol", oidc(IDP, "erin", "carol"));
        // not an OpenID Connect login: no claims, a name
        logins.put("dave", new TestingAuthenticationToken("dave", "password"));
        logins.put("anonymous", null);
        Map<String, MockHttpSession> sessions = new LinkedHashMap<>();
        logins.forEach((name, authentication) -> {
            MockHttpSession session = session(terminator);
            sessions.put(name, session);
            if (authentication != null) {
                session.setAttribute(KEY, new SecurityContextImpl(authentication));
                if (indexed) {
                    terminator.attributeAdded(new HttpSessionBindingEvent(session, KEY));
                }
            }
        });
        assertThat(terminator.indexedSessions()).isEqualTo(indexed ? 8 : 0);
        int count = (issuers != null) ? terminator.terminateSessions(subject, issuers)
                : terminator.terminateSessions(subject);
        Set<String> terminated = new TreeSet<>();
        sessions.forEach((name, session) -> {
            if (session.isInvalid()) {
                terminated.add(name);
            }
        });
        assertThat(count).isEqualTo(terminated.size());
        return terminated;
    }

    private static MockHttpSession session(HttpSessionSsfSessionTerminator terminator) {
        MockHttpSession session = new MockHttpSession();
        terminator.sessionCreated(new HttpSessionEvent(session));
        return session;
    }

    /**
     * Stores the security context in the session and tells the listener, as the servlet
     * container does.
     */
    private static void login(HttpSessionSsfSessionTerminator terminator, MockHttpSession session,
            Authentication authentication) {
        boolean replaced = session.getAttribute(KEY) != null;
        session.setAttribute(KEY, new SecurityContextImpl(authentication));
        HttpSessionBindingEvent event = new HttpSessionBindingEvent(session, KEY);
        if (replaced) {
            terminator.attributeReplaced(event);
        }
        else {
            terminator.attributeAdded(event);
        }
    }

    private static Authentication oidc(String issuer, String subject, String sessionId) {
        OidcIdToken idToken = new OidcIdToken("token", Instant.now(), Instant.now().plusSeconds(60),
                Map.of("iss", issuer, "sub", subject, "sid", sessionId, "email", subject + "@example.com",
                        "preferred_username", subject));
        DefaultOidcUser user = new DefaultOidcUser(AuthorityUtils.createAuthorityList("OIDC_USER"), idToken);
        return new OAuth2AuthenticationToken(user, user.getAuthorities(), "idp");
    }

}
