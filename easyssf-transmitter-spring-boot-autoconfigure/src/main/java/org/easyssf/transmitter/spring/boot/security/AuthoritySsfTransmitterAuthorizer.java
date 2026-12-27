package org.easyssf.transmitter.spring.boot.security;

import java.util.Collection;

import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.auth.SsfTransmitterOperation;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * Allows what the application operates a transmitter with to whoever Spring Security
 * knows the caller to be, by two authorities: one to look, and one to change, which
 * includes looking. An authority is written as Spring Security has it, with its prefix:
 * {@code ROLE_SSF_ADMIN} or {@code SCOPE_ssf.admin}.
 *
 * <p>
 * It throws what Spring Security throws for its own checks, so that a request is answered
 * the same way: an {@link AuthenticationCredentialsNotFoundException} for a caller that
 * is not authenticated, which becomes a 401 or the login, and an
 * {@link AccessDeniedException} for one that lacks the authority, which becomes a 403.
 * Code of the application that runs without a user, a scheduled job, runs what it calls
 * inside {@link SsfTransmitterAuthorizer#asSystem(Runnable)}.
 *
 * <p>
 * An application that decides by more than two authorities, by the tenant or the receiver
 * of the {@link SsfTransmitterAuthorizer.Context context} for instance, has an
 * {@link SsfTransmitterAuthorizer} bean of its own.
 */
public class AuthoritySsfTransmitterAuthorizer implements SsfTransmitterAuthorizer {

    private final AuthenticationTrustResolver trustResolver = new AuthenticationTrustResolverImpl();

    private final String readAuthority;

    private final String manageAuthority;

    /**
     * @param readAuthority the authority that allows looking; {@code null} or empty if
     * only the other does
     * @param manageAuthority the authority that allows everything
     */
    public AuthoritySsfTransmitterAuthorizer(String readAuthority, String manageAuthority) {
        Assert.hasText(manageAuthority, "manageAuthority must not be empty");
        this.readAuthority = StringUtils.hasText(readAuthority) ? readAuthority : null;
        this.manageAuthority = manageAuthority;
    }

    @Override
    public void authorize(SsfTransmitterOperation operation, Context context) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || this.trustResolver.isAnonymous(authentication)) {
            throw new AuthenticationCredentialsNotFoundException(
                    "The SSF transmitter operation " + operation.value() + " needs an authenticated caller");
        }
        Collection<? extends GrantedAuthority> authorities = authentication.getAuthorities();
        if (has(authorities, this.manageAuthority)
                || (operation.isRead() && this.readAuthority != null && has(authorities, this.readAuthority))) {
            return;
        }
        throw new AccessDeniedException("The SSF transmitter operation " + operation.value() + " needs the authority "
                + ((operation.isRead() && this.readAuthority != null)
                        ? this.readAuthority + " or " + this.manageAuthority : this.manageAuthority));
    }

    private static boolean has(Collection<? extends GrantedAuthority> authorities, String authority) {
        return authorities.stream().anyMatch((granted) -> authority.equals(granted.getAuthority()));
    }

}
