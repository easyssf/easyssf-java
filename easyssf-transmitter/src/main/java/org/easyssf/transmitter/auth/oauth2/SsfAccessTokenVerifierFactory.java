package org.easyssf.transmitter.auth.oauth2;

import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.support.SsfAssert;

/**
 * Makes what verifies the access tokens of an authorization server that are JWTs. Asked
 * when the first token of an issuer comes, so that an application starts without its
 * authorization servers.
 */
@FunctionalInterface
public interface SsfAccessTokenVerifierFactory {

    /**
     * @param issuer the issuer of the authorization server
     * @param jwkSetUri where its keys are, {@code null} to find them through its metadata
     * @return what verifies the tokens of that issuer
     * @throws RuntimeException if the verifier cannot be made, the metadata of the issuer
     * could not be read for instance; asked again later then
     */
    SsfAccessTokenVerifier create(String issuer, String jwkSetUri);

    /**
     * @param httpClient reads the metadata and the keys of the issuers
     * @return a factory of {@link NimbusSsfAccessTokenVerifier}s, for an integration that
     * has no JWT verification of its own
     */
    static SsfAccessTokenVerifierFactory nimbus(SsfHttpClient httpClient) {
        return nimbus(httpClient, SsfOAuth2Settings.DEFAULTS);
    }

    /**
     * @param httpClient reads the metadata and the keys of the issuers
     * @param settings say which {@code http} URLs they may be read from,
     * {@link SsfOAuth2Settings#allowsUrl(java.net.URI)}
     * @return a factory of {@link NimbusSsfAccessTokenVerifier}s
     */
    static SsfAccessTokenVerifierFactory nimbus(SsfHttpClient httpClient, SsfOAuth2Settings settings) {
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        SsfAssert.notNull(settings, "settings must not be null");
        return (issuer, jwkSetUri) -> NimbusSsfAccessTokenVerifier.of(issuer, jwkSetUri, httpClient, settings);
    }

}
