package org.easyssf.transmitter.auth.oauth2;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.easyssf.core.support.SsfAssert;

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

    private SsfOAuth2Settings(Builder builder) {
        this.manageScope = builder.manageScope;
        this.readScope = builder.readScope;
        this.clientCredentialsOnly = builder.clientCredentialsOnly;
        this.audiences = builder.audiences;
        this.clientIdClaims = builder.clientIdClaims;
        this.clientTokenClaims = builder.clientTokenClaims;
        this.introspectionCacheDuration = builder.introspectionCacheDuration;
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

        public SsfOAuth2Settings build() {
            return new SsfOAuth2Settings(this);
        }

    }

}
