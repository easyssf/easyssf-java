package org.easyssf.receiver.spring.boot.oidcclient;

import java.util.Collection;

import org.easyssf.core.subject.SsfSubject;

/**
 * Tells by which principal names the sessions of the subject of a security event are
 * found in a session store that indexes its sessions by principal name, as the stores of
 * Spring Session do. The principal name of a user that logged in with OpenID Connect is
 * the claim the client registration names as {@code user-name-attribute}, the {@code sub}
 * unless configured otherwise.
 *
 * <p>
 * Provide a bean of this type if the principal name is another claim than the
 * {@code sub}, or to find the sessions for subjects that do not name it: for an email
 * address, by looking the user up where the application keeps its users.
 *
 * @see SpringSessionSsfSessionTerminator
 */
@FunctionalInterface
public interface SsfPrincipalNameResolver {

    /**
     * @param subject the subject of the event
     * @return the principal names the sessions of the subject may be stored under, empty
     * if the subject does not tell. The sessions found are still compared with the
     * subject by the {@link SsfSessionMatcher}, so a name too many does no harm
     */
    Collection<String> principalNames(SsfSubject subject);

}
