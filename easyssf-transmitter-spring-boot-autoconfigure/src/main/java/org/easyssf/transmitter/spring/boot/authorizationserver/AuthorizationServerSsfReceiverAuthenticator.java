package org.easyssf.transmitter.spring.boot.authorizationserver;

import java.util.List;
import java.util.Map;

import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.auth.oauth2.AccessTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.spring.boot.oauth2.SpringSsfDpopProofVerifier;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.util.Assert;

/**
 * The receivers of an application that is a Spring Authorization Server: a receiver is a
 * registered client, and it calls the transmitter with an access token the authorization
 * server issued to it. The receiver is named by its client identifier, or as its
 * registration as a receiver names it. How the client authenticated to get the token is
 * the business of the token endpoint; every method the authorization server offers leads
 * here. What a token has to be like says {@link AccessTokenSsfReceiverAuthenticator}.
 *
 * <p>
 * The token is looked up in the {@link OAuth2AuthorizationService} if the application has
 * one as a bean, which knows opaque tokens and revoked ones. Without that bean the token
 * has to be a JWT, which is verified with the {@link JwtDecoder} of the authorization
 * server; a JWT that was revoked is accepted until it expires.
 */
public class AuthorizationServerSsfReceiverAuthenticator extends AccessTokenSsfReceiverAuthenticator {

    private final RegisteredClientRepository clients;

    private final OAuth2AuthorizationService authorizations;

    private final JwtDecoder jwtDecoder;

    /**
     * @param clients the clients of the authorization server
     * @param authorizations where the authorization server keeps the tokens it issued,
     * {@code null} if the application has not declared it
     * @param jwtDecoder verifies the access tokens of the authorization server,
     * {@code null} if there is none; used when {@code authorizations} is {@code null}
     */
    public AuthorizationServerSsfReceiverAuthenticator(RegisteredClientRepository clients,
            OAuth2AuthorizationService authorizations, JwtDecoder jwtDecoder) {
        Assert.notNull(clients, "clients must not be null");
        Assert.isTrue(authorizations != null || jwtDecoder != null,
                "one of authorizations and jwtDecoder is needed to know an access token");
        this.clients = clients;
        this.authorizations = authorizations;
        this.jwtDecoder = jwtDecoder;
        setDpopProofVerifier(new SpringSsfDpopProofVerifier());
    }

    @Override
    protected AccessToken accessToken(String token, SsfAuthenticationRequest request) {
        return (this.authorizations != null) ? issuedToken(token) : jwt(token);
    }

    /**
     * @return the active access token the authorization server issued, {@code null} if
     * there is none or its client is gone
     */
    private AccessToken issuedToken(String token) {
        OAuth2Authorization authorization = this.authorizations.findByToken(token, OAuth2TokenType.ACCESS_TOKEN);
        if (authorization == null || authorization.getAccessToken() == null
                || !authorization.getAccessToken().isActive()) {
            return null;
        }
        RegisteredClient client = this.clients.findById(authorization.getRegisteredClientId());
        if (client == null) {
            return null;
        }
        Map<String, Object> claims = authorization.getAccessToken().getClaims();
        return new AccessToken(token, client.getClientId(),
                scopes(authorization.getAccessToken().getToken().getScopes()),
                AuthorizationGrantType.CLIENT_CREDENTIALS.equals(authorization.getAuthorizationGrantType()),
                (claims != null) ? claims.get("cnf") : null);
    }

    /**
     * @return the JWT as an access token, {@code null} if it is no JWT of the
     * authorization server, has expired or names no client that exists. The authorization
     * server puts the client an access token is for into {@code aud}, and into
     * {@code sub} as well if the client got the token for itself.
     */
    private AccessToken jwt(String token) {
        Jwt jwt;
        try {
            jwt = this.jwtDecoder.decode(token);
        }
        catch (JwtException ex) {
            return null;
        }
        List<String> audience = jwt.getAudience();
        if (audience == null || audience.size() != 1) {
            return null;
        }
        RegisteredClient client = this.clients.findByClientId(audience.getFirst());
        if (client == null) {
            return null;
        }
        return new AccessToken(token, client.getClientId(), scopes(jwt.getClaimAsStringList("scope")),
                client.getClientId().equals(jwt.getSubject()), jwt.getClaim("cnf"));
    }

}
