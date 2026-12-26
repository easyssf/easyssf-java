package org.easyssf.receiver.spring.boot.oidcclient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * What a session remembers of the user whose login was taken out of it, so that the
 * session goes on for that user only: who the user was, and what the session held then. A
 * session is not to pass from one user to another with what the first left in it.
 *
 * <p>
 * It is kept in the session as a list of strings, which every way of storing sessions can
 * write: the name of the user, the issuer that named them, and the names of the
 * attributes of the session.
 */
public final class SsfRequiredAuthentication {

    /**
     * The name of the session attribute.
     */
    public static final String ATTRIBUTE = "org.easyssf.receiver.REQUIRED_AUTHENTICATION";

    private SsfRequiredAuthentication() {
    }

    /**
     * @param authentication the login that is taken out of a session
     * @param attributeNames the names of the attributes the session has
     * @return what to keep in the session under {@link #ATTRIBUTE}
     */
    public static ArrayList<String> of(Authentication authentication, Collection<String> attributeNames) {
        ArrayList<String> remembered = new ArrayList<>();
        remembered.add(String.valueOf(authentication.getName()));
        remembered.add(issuerOf(authentication));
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
     * name from the same issuer
     */
    public static boolean isSameUser(List<?> remembered, Authentication authentication) {
        return remembered.size() >= 2 && Objects.equals(remembered.get(0), authentication.getName())
                && Objects.equals(remembered.get(1), issuerOf(authentication));
    }

    /**
     * @param remembered what the session kept under {@link #ATTRIBUTE}
     * @return the names of the attributes the session held for the user before
     */
    public static List<String> attributeNames(List<?> remembered) {
        List<String> names = new ArrayList<>();
        for (int i = 2; i < remembered.size(); i++) {
            names.add(String.valueOf(remembered.get(i)));
        }
        return names;
    }

    private static String issuerOf(Authentication authentication) {
        return (authentication.getPrincipal() instanceof OidcUser user && user.getIssuer() != null)
                ? user.getIssuer().toString() : "";
    }

}
