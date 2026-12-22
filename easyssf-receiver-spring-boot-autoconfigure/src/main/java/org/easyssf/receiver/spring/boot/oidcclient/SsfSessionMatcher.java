package org.easyssf.receiver.spring.boot.oidcclient;

import java.util.Set;

import org.easyssf.core.subject.SsfSubject;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * Decides whether a local session belongs to the subject of a security event.
 */
@FunctionalInterface
public interface SsfSessionMatcher {

    /**
     * @param subject the subject of the event
     * @param authentication the authentication of a local session
     * @return whether the session belongs to the subject
     */
    boolean matches(SsfSubject subject, Authentication authentication);

    /**
     * Decides whether a local session belongs to the subject of an event of a transmitter
     * that is responsible for the given issuers
     * ({@link org.easyssf.receiver.event.SsfEventContext#subjectIssuers()}). This is what
     * {@link HttpSessionSsfSessionTerminator} calls for an event.
     *
     * <p>
     * By default the session has to be one of a user of these issuers, by the {@code iss}
     * claim the user logged in with, and to {@link #matches(SsfSubject, Authentication)
     * belong to the subject}: a user without that claim, one that did not log in with
     * OpenID Connect, is not matched. Override it to tell the issuer of a session in
     * another way, by the client registration of the login for instance.
     * @param subject the subject of the event
     * @param authentication the authentication of a local session
     * @param issuers the issuers the transmitter of the event is responsible for
     * @return whether the session belongs to the subject
     */
    default boolean matches(SsfSubject subject, Authentication authentication, Set<String> issuers) {
        Object issuer = null;
        if (authentication.getPrincipal() instanceof OidcUser oidcUser) {
            issuer = oidcUser.getClaims().get("iss");
        }
        else if (authentication.getPrincipal() instanceof OAuth2AuthenticatedPrincipal oauth2Principal) {
            issuer = oauth2Principal.getAttributes().get("iss");
        }
        return issuer != null && issuers.contains(issuer.toString()) && matches(subject, authentication);
    }

}
