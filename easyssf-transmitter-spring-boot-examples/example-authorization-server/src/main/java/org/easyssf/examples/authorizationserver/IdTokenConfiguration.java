package org.easyssf.examples.authorizationserver;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.StandardClaimNames;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

/**
 * What the authorization server tells a client about a user. Nothing of this is SSF.
 */
@Configuration(proxyBeanMethods = false)
class IdTokenConfiguration {

    /**
     * The claims of the scope {@code profile} (OpenID Connect Core 1.0, section 5.4) the
     * authorization server has for its users: their name. They go into the ID token, and
     * from there into the answer of the UserInfo endpoint.
     */
    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> profileClaims() {
        return (context) -> {
            if (OidcParameterNames.ID_TOKEN.equals(context.getTokenType().getValue())
                    && context.getAuthorizedScopes().contains(OidcScopes.PROFILE)) {
                String username = context.getPrincipal().getName();
                context.getClaims()
                    .claim(StandardClaimNames.PREFERRED_USERNAME, username)
                    .claim(StandardClaimNames.NAME, username.substring(0, 1).toUpperCase() + username.substring(1));
            }
        };
    }

}
