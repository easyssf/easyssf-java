package org.easyssf.receiver.spring.boot.oidcclient;

import java.util.Map;
import java.util.Set;

import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.receiver.session.SsfSubjectClaimsMatcher;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * {@link SsfSessionMatcher} that compares the subject of an event with the claims of the
 * user that logged in using OpenID Connect: {@code sid} for a session, {@code sub} (and
 * {@code iss}) or {@code email} for a user, and for the {@code scim} subject of a SCIM
 * Event the attributes and claims configured (see
 * {@link SsfSubjectClaimsMatcher#DEFAULT_SCIM_ATTRIBUTE_CLAIMS}).
 */
public class OidcSsfSessionMatcher implements SsfSessionMatcher {

    private final Map<String, String> scimAttributeClaims;

    public OidcSsfSessionMatcher() {
        this(SsfSubjectClaimsMatcher.DEFAULT_SCIM_ATTRIBUTE_CLAIMS);
    }

    /**
     * @param scimAttributeClaims the attributes of a {@code scim} subject and the claim
     * each is compared with
     */
    public OidcSsfSessionMatcher(Map<String, String> scimAttributeClaims) {
        SsfAssert.notNull(scimAttributeClaims, "scimAttributeClaims must not be null");
        this.scimAttributeClaims = Map.copyOf(scimAttributeClaims);
    }

    @Override
    public boolean matches(SsfSubject subject, Authentication authentication) {
        return SsfSubjectClaimsMatcher.matches(subject, claims(authentication), authentication.getName(),
                this.scimAttributeClaims);
    }

    @Override
    public boolean matches(SsfSubject subject, Authentication authentication, Set<String> issuers) {
        return SsfSubjectClaimsMatcher.matches(subject, claims(authentication), authentication.getName(),
                this.scimAttributeClaims, issuers);
    }

    /**
     * @return what a session subject is compared with, the {@code sid} claim; for the
     * index of the {@link HttpSessionSsfSessionTerminator}
     */
    static String sessionId(Authentication authentication) {
        Object sessionId = claims(authentication).get("sid");
        return (sessionId != null) ? sessionId.toString() : null;
    }

    /**
     * @return what the {@code sub} of an {@code iss_sub} identifier and an opaque user
     * are compared with: the {@code sub} claim, or the name of the authentication if
     * there is none; for the index of the {@link HttpSessionSsfSessionTerminator}
     */
    static String subject(Authentication authentication) {
        Object subject = claims(authentication).get("sub");
        return (subject != null) ? subject.toString() : authentication.getName();
    }

    private static Map<String, Object> claims(Authentication authentication) {
        Object principal = authentication.getPrincipal();
        if (principal instanceof OidcUser oidcUser) {
            return oidcUser.getClaims();
        }
        if (principal instanceof OAuth2AuthenticatedPrincipal oauth2Principal) {
            return oauth2Principal.getAttributes();
        }
        return Map.of();
    }

}
