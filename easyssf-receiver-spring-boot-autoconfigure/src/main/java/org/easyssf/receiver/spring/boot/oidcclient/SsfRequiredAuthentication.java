package org.easyssf.receiver.spring.boot.oidcclient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * What a session remembers of the user whose login was taken out of it, so that the
 * session goes on for that user only: who the user was, and what the session held then. A
 * session is not to pass from one user to another with what the first left in it.
 *
 * <p>
 * It is kept in the session as a list of strings, which every way of storing sessions can
 * write: the {@code sub} of the user, the issuer that named them, the client registration
 * they logged in through, and the names of the attributes of the session.
 *
 * <p>
 * A user is who the ID token says: its {@code iss} and {@code sub}, which an issuer never
 * gives to another account (OpenID Connect Core 1.0, section 2). The name of the login is
 * not compared. An application may take it from a claim that passes on, as
 * {@code preferred_username} or {@code email} does when an account is renamed or deleted
 * and its name given to the next one. A login without an ID token says nothing that
 * identifies its user for good, so a session never goes on with what it held after one.
 */
public final class SsfRequiredAuthentication {

    /**
     * The name of the session attribute.
     */
    public static final String ATTRIBUTE = "org.easyssf.receiver.REQUIRED_AUTHENTICATION";

    /**
     * Where the names of the attributes begin, after the subject, the issuer and the
     * client registration.
     */
    private static final int FIRST_ATTRIBUTE_NAME = 3;

    private SsfRequiredAuthentication() {
    }

    /**
     * @param authentication the login that is taken out of a session
     * @param attributeNames the names of the attributes the session has
     * @return what to keep in the session under {@link #ATTRIBUTE}
     */
    public static ArrayList<String> of(Authentication authentication, Collection<String> attributeNames) {
        ArrayList<String> remembered = new ArrayList<>();
        remembered.add(subjectOf(authentication));
        remembered.add(issuerOf(authentication));
        remembered.add(registrationOf(authentication));
        for (String name : attributeNames) {
            if (!ATTRIBUTE.equals(name)) {
                remembered.add(name);
            }
        }
        return remembered;
    }

    /**
     * @param remembered what the session kept under {@link #ATTRIBUTE}
     * @param authentication the user who logged in now
     * @return whether that is the user whose login was taken out of the session: the same
     * {@code sub} from the same issuer, through the same client registration. Never for a
     * login without an ID token, before or now: nothing of it says who the user is
     */
    public static boolean isSameUser(List<?> remembered, Authentication authentication) {
        String subject = subjectOf(authentication);
        String issuer = issuerOf(authentication);
        return remembered.size() >= FIRST_ATTRIBUTE_NAME && !subject.isEmpty() && !issuer.isEmpty()
                && Objects.equals(remembered.get(0), subject) && Objects.equals(remembered.get(1), issuer)
                && Objects.equals(remembered.get(2), registrationOf(authentication));
    }

    /**
     * @param remembered what the session kept under {@link #ATTRIBUTE}
     * @return the names of the attributes the session held for the user before
     */
    public static List<String> attributeNames(List<?> remembered) {
        List<String> names = new ArrayList<>();
        for (int i = FIRST_ATTRIBUTE_NAME; i < remembered.size(); i++) {
            names.add(String.valueOf(remembered.get(i)));
        }
        return names;
    }

    /**
     * The {@code sub} of the ID token of a login with OpenID Connect, empty for any other
     * login.
     */
    private static String subjectOf(Authentication authentication) {
        return (authentication.getPrincipal() instanceof OidcUser user && user.getSubject() != null) ? user.getSubject()
                : "";
    }

    private static String issuerOf(Authentication authentication) {
        return (authentication.getPrincipal() instanceof OidcUser user && user.getIssuer() != null)
                ? user.getIssuer().toString() : "";
    }

    /**
     * The client registration of a login with OAuth 2.0 or OpenID Connect, empty for any
     * other login.
     */
    private static String registrationOf(Authentication authentication) {
        return (authentication instanceof OAuth2AuthenticationToken token) ? token.getAuthorizedClientRegistrationId()
                : "";
    }

}
