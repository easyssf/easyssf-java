package org.easyssf.receiver.spring.boot.oidcclient;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jakarta.servlet.http.HttpSessionEvent;

import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A session whose user had to log in again goes on for that user, and for nobody else
 * with what it held.
 */
class SsfRequiredAuthenticationListenerTests {

    private static final String KEY = HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;

    private static final String IDP = "https://idp.example";

    private final HttpSessionSsfSessionTerminator terminator = new HttpSessionSsfSessionTerminator(
            new OidcSsfSessionMatcher());

    private final SsfRequiredAuthenticationListener listener = new SsfRequiredAuthenticationListener();

    @AfterEach
    void reset() {
        RequestContextHolder.resetRequestAttributes();
    }

    /**
     * A session of alice with a cart, whose login was taken out.
     */
    private MockHttpSession sessionOfAliceWhoHasToLogInAgain() {
        MockHttpSession session = new MockHttpSession();
        this.terminator.sessionCreated(new HttpSessionEvent(session));
        session.setAttribute("cart", "3 items");
        session.setAttribute(KEY, new SecurityContextImpl(oidc(IDP, "alice")));
        assertThat(this.terminator.requireAuthentication(SsfSubject.from(SsfSubjectIdentifiers.issSub(IDP, "alice")),
                Set.of(IDP)))
            .isEqualTo(1);
        assertThat(session.getAttribute(KEY)).isNull();
        // who it was for and what it held, and not the login itself
        assertThat((List<Object>) session.getAttribute(SsfRequiredAuthentication.ATTRIBUTE)).containsExactly("alice",
                IDP, "idp", "cart");
        return session;
    }

    /**
     * What Spring Security does and tells after a login with the browser.
     */
    private void login(MockHttpSession session, Authentication authentication) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        session.setAttribute("SPRING_SECURITY_SAVED_REQUEST", "/orders");
        session.setAttribute(KEY, new SecurityContextImpl(authentication));
        this.listener.onApplicationEvent(new InteractiveAuthenticationSuccessEvent(authentication, getClass()));
    }

    @Test
    void anotherUserWhoLogsInFindsNothingOfTheUserBefore() {
        MockHttpSession session = sessionOfAliceWhoHasToLogInAgain();
        login(session, oidc(IDP, "mallory"));
        assertThat(session.getAttribute("cart")).isNull();
        assertThat(session.getAttribute(SsfRequiredAuthentication.ATTRIBUTE)).isNull();
        // the login of the other user, and what belongs to it, is as it was
        assertThat(session.isInvalid()).isFalse();
        assertThat(session.getAttribute(KEY)).isNotNull();
        assertThat(session.getAttribute("SPRING_SECURITY_SAVED_REQUEST")).isEqualTo("/orders");
    }

    @Test
    void userOfTheSameNameFromAnotherIssuerIsAnotherUser() {
        MockHttpSession session = sessionOfAliceWhoHasToLogInAgain();
        login(session, oidc("https://other.example", "alice"));
        assertThat(session.getAttribute("cart")).isNull();
    }

    @Test
    void userOfTheSameNameFromAnotherClientRegistrationIsAnotherUser() {
        // a login without an ID token names no issuer: the registration it came through
        // is what tells two providers apart that both have an "alice"
        MockHttpSession session = new MockHttpSession();
        this.terminator.sessionCreated(new HttpSessionEvent(session));
        session.setAttribute("cart", "3 items");
        session.setAttribute(KEY, new SecurityContextImpl(oauth2("github", "alice")));
        session.setAttribute(SsfRequiredAuthentication.ATTRIBUTE,
                SsfRequiredAuthentication.of(oauth2("github", "alice"), List.of("cart")));
        session.removeAttribute(KEY);

        login(session, oauth2("gitlab", "alice"));
        assertThat(session.getAttribute("cart")).isNull();
        assertThat(session.getAttribute(SsfRequiredAuthentication.ATTRIBUTE)).isNull();
    }

    @Test
    void sameUserOfALoginWithoutAnIssuerGoesOnWithTheSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("cart", "3 items");
        session.setAttribute(SsfRequiredAuthentication.ATTRIBUTE,
                SsfRequiredAuthentication.of(oauth2("github", "alice"), List.of("cart")));
        login(session, oauth2("github", "alice"));
        assertThat(session.getAttribute("cart")).isEqualTo("3 items");
    }

    @Test
    void sameUserGoesOnWithTheSession() {
        MockHttpSession session = sessionOfAliceWhoHasToLogInAgain();
        login(session, oidc(IDP, "alice"));
        assertThat(session.getAttribute("cart")).isEqualTo("3 items");
        assertThat(session.getAttribute(SsfRequiredAuthentication.ATTRIBUTE)).isNull();
        assertThat(session.getAttribute(KEY)).isNotNull();
    }

    @Test
    void loginToASessionNobodyHadToLogInAgainToChangesNothing() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("cart", "3 items");
        login(session, oidc(IDP, "mallory"));
        assertThat(session.getAttribute("cart")).isEqualTo("3 items");
        // nor does a login outside of a request
        RequestContextHolder.resetRequestAttributes();
        this.listener.onApplicationEvent(new InteractiveAuthenticationSuccessEvent(oidc(IDP, "mallory"), getClass()));
    }

    /**
     * A login with OAuth 2.0 alone: a user of the user info endpoint, no ID token.
     */
    private static Authentication oauth2(String registrationId, String name) {
        DefaultOAuth2User user = new DefaultOAuth2User(AuthorityUtils.createAuthorityList("OAUTH2_USER"),
                Map.of("login", name), "login");
        return new OAuth2AuthenticationToken(user, user.getAuthorities(), registrationId);
    }

    private static Authentication oidc(String issuer, String subject) {
        OidcIdToken idToken = new OidcIdToken("token", Instant.now(), Instant.now().plusSeconds(60),
                Map.of("iss", issuer, "sub", subject, "sid", "sid-" + subject));
        DefaultOidcUser user = new DefaultOidcUser(AuthorityUtils.createAuthorityList("OIDC_USER"), idToken);
        return new OAuth2AuthenticationToken(user, user.getAuthorities(), "idp");
    }

}
