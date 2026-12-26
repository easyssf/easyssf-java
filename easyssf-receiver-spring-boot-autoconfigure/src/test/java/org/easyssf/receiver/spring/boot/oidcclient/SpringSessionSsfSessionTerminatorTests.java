package org.easyssf.receiver.spring.boot.oidcclient;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.easyssf.core.subject.SsfSubject;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.MapSession;
import org.springframework.session.PrincipalNameIndexResolver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.aliases;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.complex;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.email;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.issSub;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.scim;

/**
 * The sessions an event terminates in a store of Spring Session, which finds sessions by
 * principal name only.
 */
class SpringSessionSsfSessionTerminatorTests {

    private static final String IDP = "https://idp.example";

    private static final String OTHER = "https://other.example";

    private final IndexedSessions sessions = new IndexedSessions();

    private final SpringSessionSsfSessionTerminator<MapSession> terminator = new SpringSessionSsfSessionTerminator<>(
            this.sessions, new OidcSsfSessionMatcher(), new DefaultSsfPrincipalNameResolver());

    @Test
    void userOfAnotherIssuerWithTheSameSubjectKeepsItsSessions() {
        String here = login(oidc(IDP, "alice", "sid-1", "sub"));
        String there = login(oidc(OTHER, "alice", "sid-2", "sub"));

        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isEqualTo(1);
        assertThat(this.sessions.ids()).containsExactly(there).doesNotContain(here);
        // an identifier that names no issuer does not reach them either
        assertThat(this.terminator.terminateSessions(SsfSubject.from(opaque("alice")), Set.of(IDP))).isZero();
        assertThat(this.sessions.ids()).containsExactly(there);
    }

    @Test
    void sessionWhoseUserHasToLogInAgainStaysInTheStoreWithoutItsLogin() {
        String named = login(oidc(IDP, "alice", "sid-1", "sub"));
        String other = login(oidc(IDP, "alice", "sid-2", "sub"));
        String there = login(oidc(OTHER, "alice", "sid-1", "sub"));
        this.sessions.findById(named).setAttribute("cart", "3 items");

        assertThat(this.terminator
            .requireAuthentication(SsfSubject.from(complex(issSub(IDP, "alice"), opaque("sid-1"))), Set.of(IDP)))
            .isEqualTo(1);
        // no session is gone
        assertThat(this.sessions.ids()).containsExactlyInAnyOrder(named, other, there);
        MapSession session = this.sessions.findById(named);
        assertThat((Object) session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY))
            .isNull();
        assertThat((String) session.getAttribute("cart")).isEqualTo("3 items");
        // the other sessions keep their login
        assertThat((Object) this.sessions.findById(other)
            .getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY)).isNotNull();
        assertThat((Object) this.sessions.findById(there)
            .getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY)).isNotNull();
        // it remembers whose it was and what it held, for the login that follows
        assertThat((List<Object>) session.getAttribute(SsfRequiredAuthentication.ATTRIBUTE)).containsExactly("alice",
                IDP, "idp", "cart");
        // and the session is found under the name of its user no more
        assertThat(this.sessions.findByPrincipalName("alice")).doesNotContainKey(named).containsKey(other);
    }

    @Test
    void sessionEventEndsTheSessionItNamesAndNoOtherOfTheUser() {
        String named = login(oidc(IDP, "alice", "sid-1", "sub"));
        String other = login(oidc(IDP, "alice", "sid-2", "sub"));
        String bob = login(oidc(IDP, "bob", "sid-1", "sub"));

        // the subject of Keycloak's events: the user and the session
        assertThat(this.terminator.terminateSessions(SsfSubject.from(complex(issSub(IDP, "alice"), opaque("sid-1"))),
                Set.of(IDP)))
            .isEqualTo(1);
        assertThat(this.sessions.ids()).containsExactly(other, bob).doesNotContain(named);
    }

    @Test
    void subjectThatDoesNotNameItsUserByTheSubEndsNoSession() {
        login(oidc(IDP, "alice", "sid-1", "sub"));

        assertThat(this.terminator.terminateSessions(SsfSubject.from(email("alice@example.com")), Set.of(IDP)))
            .isZero();
        // a session without its user: the store has no index for the sid
        assertThat(this.terminator.terminateSessions(SsfSubject.from(Map.of("session", opaque("sid-1"))), Set.of(IDP)))
            .isZero();
        assertThat(this.terminator.terminateSessions(SsfSubject.from(opaque("sid-1")), Set.of(IDP))).isZero();
        assertThat(this.terminator.terminateSessions(SsfSubject.empty(), Set.of(IDP))).isZero();
        assertThat(this.sessions.ids()).hasSize(1);
    }

    @Test
    void userEventEndsAllSessionsOfTheUser() {
        login(oidc(IDP, "alice", "sid-1", "sub"));
        login(oidc(IDP, "alice", "sid-2", "sub"));
        String bob = login(oidc(IDP, "bob", "sid-3", "sub"));
        String anonymous = this.sessions.save(Map.of());

        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isEqualTo(2);
        assertThat(this.sessions.ids()).containsExactly(bob, anonymous);
        // Keycloak's logout of all sessions of a user
        assertThat(this.terminator.terminateSessions(SsfSubject.from(complex(issSub(IDP, "bob"), opaque("ALL"))),
                Set.of(IDP)))
            .isEqualTo(1);
        assertThat(this.sessions.ids()).containsExactly(anonymous);
    }

    @Test
    void scimResourceAndAliasesAreLookedUpByWhatTheySayAboutTheSub() {
        String alice = login(oidc(IDP, "alice", "sid-1", "sub"));
        String bob = login(oidc(IDP, "bob", "sid-2", "sub"));
        String carol = login(oidc(IDP, "carol", "sid-3", "sub"));

        // externalId and id are compared with the sub
        assertThat(this.terminator.terminateSessions(SsfSubject.from(scim("/Users/2b2f880a", "alice")), Set.of(IDP)))
            .isEqualTo(1);
        assertThat(this.terminator.terminateSessions(SsfSubject.from(scim("/Users/bob")), Set.of(IDP))).isEqualTo(1);
        assertThat(this.terminator.terminateSessions(
                SsfSubject.from(aliases(List.of(email("nobody@example.com"), issSub(IDP, "carol")))), Set.of(IDP)))
            .isEqualTo(1);
        assertThat(this.sessions.ids()).doesNotContain(alice, bob, carol).isEmpty();
    }

    @Test
    void resolverOfTheApplicationFindsSessionsTheDefaultOneCannot() {
        // the principal name of this application is the email address
        String alice = login(oidc(IDP, "alice", "sid-1", "email"));
        login(oidc(IDP, "bob", "sid-2", "email"));
        assertThat(this.terminator.terminateSessions(SsfSubject.from(issSub(IDP, "alice")), Set.of(IDP))).isZero();

        SsfPrincipalNameResolver byEmail = (subject) -> {
            String name = (subject.email() != null) ? subject.email() : subject.subject() + "@example.com";
            return List.of(name);
        };
        SpringSessionSsfSessionTerminator<MapSession> terminator = new SpringSessionSsfSessionTerminator<>(
                this.sessions, new OidcSsfSessionMatcher(), byEmail);
        assertThat(terminator.terminateSessions(SsfSubject.from(email("alice@example.com")), Set.of(IDP))).isEqualTo(1);
        assertThat(this.sessions.ids()).doesNotContain(alice).hasSize(1);
        // a name too many does no harm: the matcher decides
        assertThat(terminator.terminateSessions(SsfSubject.from(issSub(OTHER, "bob")), Set.of(IDP, OTHER))).isZero();
        assertThat(terminator.terminateSessions(SsfSubject.from(issSub(IDP, "bob")), Set.of(IDP))).isEqualTo(1);
    }

    @Test
    void withoutIssuersTheSessionsOfTheSubjectAreTerminatedWhateverTheirIssuer() {
        login(oidc(IDP, "alice", "sid-1", "sub"));
        login(oidc(OTHER, "alice", "sid-2", "sub"));
        assertThat(this.terminator.terminateSessions(SsfSubject.from(opaque("alice")))).isEqualTo(2);
    }

    private String login(Authentication authentication) {
        return this.sessions.save(Map.of(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                new SecurityContextImpl(authentication)));
    }

    private static Authentication oidc(String issuer, String subject, String sessionId, String userNameAttribute) {
        OidcIdToken idToken = new OidcIdToken("token", Instant.now(), Instant.now().plusSeconds(60),
                Map.of("iss", issuer, "sub", subject, "sid", sessionId, "email", subject + "@example.com"));
        DefaultOidcUser user = new DefaultOidcUser(AuthorityUtils.createAuthorityList("OIDC_USER"), idToken,
                userNameAttribute);
        return new OAuth2AuthenticationToken(user, user.getAuthorities(), "idp");
    }

    /**
     * A session store in memory that finds its sessions the way the stores of Spring
     * Session do: by the principal name Spring Session resolves for a session, and by no
     * other index.
     */
    private static final class IndexedSessions implements FindByIndexNameSessionRepository<MapSession> {

        private final Map<String, MapSession> sessions = new ConcurrentHashMap<>();

        private final PrincipalNameIndexResolver<MapSession> principalNames = new PrincipalNameIndexResolver<>();

        private int created;

        String save(Map<String, Object> attributes) {
            MapSession session = new MapSession("session-" + (++this.created));
            attributes.forEach(session::setAttribute);
            save(session);
            return session.getId();
        }

        List<String> ids() {
            return this.sessions.keySet().stream().sorted().toList();
        }

        @Override
        public Map<String, MapSession> findByIndexNameAndIndexValue(String indexName, String indexValue) {
            Map<String, MapSession> found = new LinkedHashMap<>();
            if (PRINCIPAL_NAME_INDEX_NAME.equals(indexName)) {
                this.sessions.forEach((id, session) -> {
                    if (indexValue.equals(this.principalNames.resolveIndexValueFor(session))) {
                        found.put(id, session);
                    }
                });
            }
            return found;
        }

        @Override
        public MapSession createSession() {
            return new MapSession();
        }

        @Override
        public void save(MapSession session) {
            this.sessions.put(session.getId(), session);
        }

        @Override
        public MapSession findById(String id) {
            return this.sessions.get(id);
        }

        @Override
        public void deleteById(String id) {
            this.sessions.remove(id);
        }

    }

}
