package org.easyssf.transmitter.auth.oauth2;

import java.net.URI;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.settings.SsfPushEndpointPatterns;

/**
 * What holds for all receivers of a transmitter that call with an access token of an
 * authorization server, whatever that is: the scopes, whose tokens are accepted, and how
 * the claims of a token are read.
 */
public final class SsfOAuth2Settings {

    /**
     * The settings nobody changed.
     */
    public static final SsfOAuth2Settings DEFAULTS = builder().build();

    private final String manageScope;

    private final String readScope;

    private final boolean clientCredentialsOnly;

    private final List<String> audiences;

    private final List<String> clientIdClaims;

    private final Map<String, String> clientTokenClaims;

    private final Duration introspectionCacheDuration;

    private final List<String> insecureUrlPatterns;

    private SsfOAuth2Settings(Builder builder) {
        this.manageScope = builder.manageScope;
        this.readScope = builder.readScope;
        this.clientCredentialsOnly = builder.clientCredentialsOnly;
        this.audiences = builder.audiences;
        this.clientIdClaims = builder.clientIdClaims;
        this.clientTokenClaims = builder.clientTokenClaims;
        this.introspectionCacheDuration = builder.introspectionCacheDuration;
        this.insecureUrlPatterns = builder.insecureUrlPatterns;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * @return the scope that allows everything
     */
    public String manageScope() {
        return this.manageScope;
    }

    /**
     * @return the scope that allows reading
     */
    public String readScope() {
        return this.readScope;
    }

    /**
     * @return whether only a token of the client itself is accepted, and not one a user
     * got for the client
     */
    public boolean clientCredentialsOnly() {
        return this.clientCredentialsOnly;
    }

    /**
     * @return what the {@code aud} of a token of another authorization server has to name
     * one of; empty for the issuer of the transmitter that is called
     */
    public List<String> audiences() {
        return this.audiences;
    }

    /**
     * @return the claims the client of such a token is read from, the first that is there
     */
    public List<String> clientIdClaims() {
        return this.clientIdClaims;
    }

    /**
     * @return how such a token shows that the client got it for itself, see
     * {@link IssuerSsfReceiverAuthenticator#setClientTokenClaims(Map)}
     */
    public Map<String, String> clientTokenClaims() {
        return this.clientTokenClaims;
    }

    /**
     * @return for how long the answer of an introspection endpoint for an active token is
     * kept
     */
    public Duration introspectionCacheDuration() {
        return this.introspectionCacheDuration;
    }

    /**
     * @return the patterns of the {@code http} URLs of authorization servers the
     * transmitter calls without TLS; none by default
     */
    public List<String> insecureUrlPatterns() {
        return this.insecureUrlPatterns;
    }

    /**
     * Whether the transmitter calls an authorization server at a URL: for its metadata,
     * its keys or its introspection endpoint. Access tokens, the secret of a client and
     * the keys tokens are trusted by go there or come from there (RFC 7662, section 4;
     * RFC 8414, section 6.1), so it has to be an {@code https} URL. An {@code http} URL
     * is called if it is one of a loopback address, or fits one of the
     * {@link #insecureUrlPatterns()}, which is for development. A URL with user
     * information is never called.
     * @param url the URL, may be {@code null}
     */
    public boolean allowsUrl(URI url) {
        // no user information: a client authenticates to an authorization server with
        // its credentials, not with a password in a URL
        if (url == null || url.getHost() == null || url.getRawUserInfo() != null) {
            return false;
        }
        if ("https".equalsIgnoreCase(url.getScheme())) {
            return true;
        }
        return "http".equalsIgnoreCase(url.getScheme())
                && (SsfUris.isLoopback(url) || SsfPushEndpointPatterns.matches(this.insecureUrlPatterns, url));
    }

    /**
     * Sets on an authenticator what is the same for every source of access tokens.
     */
    public void applyTo(AccessTokenSsfReceiverAuthenticator authenticator) {
        SsfAssert.notNull(authenticator, "authenticator must not be null");
        authenticator.setManageScope(this.manageScope);
        authenticator.setReadScope(this.readScope);
        authenticator.setClientCredentialsOnly(this.clientCredentialsOnly);
    }

    /**
     * Builds {@link SsfOAuth2Settings}.
     */
    public static final class Builder {

        private String manageScope = AccessTokenSsfReceiverAuthenticator.DEFAULT_MANAGE_SCOPE;

        private String readScope = AccessTokenSsfReceiverAuthenticator.DEFAULT_READ_SCOPE;

        private boolean clientCredentialsOnly = true;

        private List<String> audiences = List.of();

        private List<String> clientIdClaims = IssuerSsfReceiverAuthenticator.DEFAULT_CLIENT_ID_CLAIMS;

        private Map<String, String> clientTokenClaims = IssuerSsfReceiverAuthenticator.DEFAULT_CLIENT_TOKEN_CLAIMS;

        private Duration introspectionCacheDuration = Duration.ZERO;

        private List<String> insecureUrlPatterns = List.of();

        private Builder() {
        }

        /**
         * @param manageScope the scope that allows everything,
         * {@value AccessTokenSsfReceiverAuthenticator#DEFAULT_MANAGE_SCOPE} by default
         */
        public Builder manageScope(String manageScope) {
            SsfAssert.hasText(manageScope, "manageScope must not be empty");
            this.manageScope = manageScope;
            return this;
        }

        /**
         * @param readScope the scope that allows reading,
         * {@value AccessTokenSsfReceiverAuthenticator#DEFAULT_READ_SCOPE} by default
         */
        public Builder readScope(String readScope) {
            SsfAssert.hasText(readScope, "readScope must not be empty");
            this.readScope = readScope;
            return this;
        }

        /**
         * @param clientCredentialsOnly whether only a token of the client itself is
         * accepted, {@code true} by default
         */
        public Builder clientCredentialsOnly(boolean clientCredentialsOnly) {
            this.clientCredentialsOnly = clientCredentialsOnly;
            return this;
        }

        /**
         * @param audiences what the {@code aud} of a token has to name one of; empty,
         * which is the default, for the issuer of the transmitter that is called
         */
        public Builder audiences(List<String> audiences) {
            SsfAssert.notNull(audiences, "audiences must not be null");
            this.audiences = List.copyOf(audiences);
            return this;
        }

        /**
         * @param clientIdClaims the claims the client of a token is read from; empty for
         * the default, {@code client_id} and {@code azp}
         */
        public Builder clientIdClaims(List<String> clientIdClaims) {
            SsfAssert.notNull(clientIdClaims, "clientIdClaims must not be null");
            this.clientIdClaims = clientIdClaims.isEmpty() ? IssuerSsfReceiverAuthenticator.DEFAULT_CLIENT_ID_CLAIMS
                    : List.copyOf(clientIdClaims);
            return this;
        }

        /**
         * @param clientTokenClaims how a token shows that the client got it for itself;
         * empty for the default, its {@code sub} is the client
         */
        public Builder clientTokenClaims(Map<String, String> clientTokenClaims) {
            SsfAssert.notNull(clientTokenClaims, "clientTokenClaims must not be null");
            this.clientTokenClaims = clientTokenClaims.isEmpty()
                    ? IssuerSsfReceiverAuthenticator.DEFAULT_CLIENT_TOKEN_CLAIMS : Map.copyOf(clientTokenClaims);
            return this;
        }

        /**
         * @param introspectionCacheDuration for how long the answer of an introspection
         * endpoint for an active token is kept; zero, which is the default, to ask every
         * time
         */
        public Builder introspectionCacheDuration(Duration introspectionCacheDuration) {
            SsfAssert.isTrue(introspectionCacheDuration != null && !introspectionCacheDuration.isNegative(),
                    "introspectionCacheDuration must not be negative");
            this.introspectionCacheDuration = introspectionCacheDuration;
            return this;
        }

        /**
         * @param insecureUrlPatterns patterns of the {@code http} URLs of authorization
         * servers the transmitter calls without TLS, for their metadata, their keys and
         * their introspection endpoint; in the form of the patterns for push endpoints,
         * {@code http://keycloak:8080/*} or {@code http://*} for any. For development:
         * what is read over http can be changed by whoever is on the way, and with the
         * keys of an authorization server so can every token
         */
        public Builder insecureUrlPatterns(Collection<String> insecureUrlPatterns) {
            SsfAssert.notNull(insecureUrlPatterns, "insecureUrlPatterns must not be null");
            SsfPushEndpointPatterns.validate(insecureUrlPatterns);
            for (String pattern : insecureUrlPatterns) {
                SsfAssert.isTrue("http".equals(SsfPushEndpointPatterns.schemeOf(pattern)),
                        "A pattern for insecure URLs is one for http URLs: " + SsfUris.forMessage(pattern));
            }
            this.insecureUrlPatterns = List.copyOf(insecureUrlPatterns);
            return this;
        }

        public SsfOAuth2Settings build() {
            return new SsfOAuth2Settings(this);
        }

    }

}
