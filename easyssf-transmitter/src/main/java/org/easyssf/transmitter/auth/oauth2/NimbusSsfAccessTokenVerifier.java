package org.easyssf.transmitter.auth.oauth2;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.text.ParseException;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpException;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.jwk.source.RateLimitReachedException;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.Resource;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

/**
 * Verifies the access tokens of one authorization server that are JWTs (RFC 9068) with
 * Nimbus JOSE + JWT: the signature with a key of the JWK Set of the issuer, made with an
 * RSA or EC algorithm, that {@code iss} is the issuer, and that the token has an
 * {@code exp} that has not passed. For an application or an integration that has no JWT
 * verification of its own to put behind {@link SsfAccessTokenVerifier}; the Spring Boot
 * starter uses the {@code JwtDecoder} of Spring Security instead.
 *
 * <p>
 * The keys are read with the {@link SsfHttpClient}, kept, and read again when a token
 * names one that is not known, as {@code JWKSourceBuilder} of Nimbus does it. They are
 * read from an {@code https} URL, or from an {@code http} URL of a loopback address.
 */
public final class NimbusSsfAccessTokenVerifier implements SsfAccessTokenVerifier {

    /** RFC 9068, section 2.1 */
    private static final JOSEObjectType ACCESS_TOKEN_TYPE = new JOSEObjectType("at+jwt");

    /** RFC 9068, section 4: the type with its media type written out */
    private static final JOSEObjectType ACCESS_TOKEN_MEDIA_TYPE = new JOSEObjectType("application/at+jwt");

    private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

    /**
     * @param issuer the issuer of the authorization server, the {@code iss} of its tokens
     * @param jwkSetUri where its keys are
     * @param httpClient reads the keys
     */
    public NimbusSsfAccessTokenVerifier(String issuer, URI jwkSetUri, SsfHttpClient httpClient) {
        this(issuer, jwkSetUri, httpClient, SsfOAuth2Settings.DEFAULTS);
    }

    /**
     * @param issuer the issuer of the authorization server, the {@code iss} of its tokens
     * @param jwkSetUri where its keys are
     * @param httpClient reads the keys
     * @param settings say which {@code http} URLs the keys may be read from,
     * {@link SsfOAuth2Settings#allowsUrl(URI)}
     */
    public NimbusSsfAccessTokenVerifier(String issuer, URI jwkSetUri, SsfHttpClient httpClient,
            SsfOAuth2Settings settings) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(jwkSetUri, "jwkSetUri must not be null");
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        SsfAssert.notNull(settings, "settings must not be null");
        SsfAssert.isTrue(settings.allowsUrl(jwkSetUri), "jwkSetUri must be an https URL, or an http URL of a "
                + "loopback address or one that is allowed for development");
        URL keys;
        try {
            keys = jwkSetUri.toURL();
        }
        catch (IOException | IllegalArgumentException ex) {
            throw new IllegalArgumentException("The JWK Set URI is no URL", ex);
        }
        Set<JWSAlgorithm> algorithms = new LinkedHashSet<>(JWSAlgorithm.Family.RSA);
        algorithms.addAll(JWSAlgorithm.Family.EC);
        this.processor.setJWSKeySelector(new JWSVerificationKeySelector<>(algorithms,
                JWKSourceBuilder.<SecurityContext>create(keys, (url) -> read(httpClient, url)).build()));
        // RFC 9068, section 2.1 names at+jwt; authorization servers that are older say
        // JWT or nothing
        this.processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(ACCESS_TOKEN_TYPE,
                ACCESS_TOKEN_MEDIA_TYPE, JOSEObjectType.JWT, null));
        this.processor.setJWTClaimsSetVerifier(
                new DefaultJWTClaimsVerifier<>(new JWTClaimsSet.Builder().issuer(issuer).build(), Set.of("exp")));
    }

    /**
     * A verifier that reads the keys with the HTTP client of the JDK.
     */
    public NimbusSsfAccessTokenVerifier(String issuer, URI jwkSetUri) {
        this(issuer, jwkSetUri, new JdkSsfHttpClient());
    }

    /**
     * A verifier with the keys at a JWK Set URI, or with the ones the metadata of the
     * issuer names where there is none.
     * @param issuer the issuer of the authorization server
     * @param jwkSetUri where its keys are, {@code null} or blank to find them through its
     * metadata, see {@link #ofIssuer(String, SsfHttpClient)}
     * @param httpClient reads the metadata and the keys
     * @throws IllegalArgumentException if the JWK Set URI is no URL the keys may be read
     * from
     * @throws IllegalStateException if the metadata is needed and cannot be read
     */
    public static NimbusSsfAccessTokenVerifier of(String issuer, String jwkSetUri, SsfHttpClient httpClient) {
        return of(issuer, jwkSetUri, httpClient, SsfOAuth2Settings.DEFAULTS);
    }

    /**
     * A verifier with the keys at a JWK Set URI, or with the ones the metadata of the
     * issuer names where there is none.
     * @param settings say which {@code http} URLs the metadata and the keys may be read
     * from, {@link SsfOAuth2Settings#allowsUrl(URI)}
     * @see #of(String, String, SsfHttpClient)
     */
    public static NimbusSsfAccessTokenVerifier of(String issuer, String jwkSetUri, SsfHttpClient httpClient,
            SsfOAuth2Settings settings) {
        if (jwkSetUri == null || jwkSetUri.isBlank()) {
            return ofIssuer(issuer, httpClient, settings);
        }
        return new NimbusSsfAccessTokenVerifier(issuer, URI.create(jwkSetUri), httpClient, settings);
    }

    /**
     * A verifier with the keys the metadata of the issuer names ({@code jwks_uri}):
     * OpenID Connect Discovery 1.0, section 4, or RFC 8414, section 3.
     * @param issuer the issuer of the authorization server
     * @param httpClient reads the metadata and the keys
     * @throws IllegalStateException if the metadata cannot be read, is not of the issuer
     * (RFC 8414, section 3.3) or names no keys
     */
    public static NimbusSsfAccessTokenVerifier ofIssuer(String issuer, SsfHttpClient httpClient) {
        return ofIssuer(issuer, httpClient, SsfOAuth2Settings.DEFAULTS);
    }

    /**
     * A verifier with the keys the metadata of the issuer names.
     * @param settings say which {@code http} URLs the metadata and the keys may be read
     * from, {@link SsfOAuth2Settings#allowsUrl(URI)}
     * @see #ofIssuer(String, SsfHttpClient)
     */
    public static NimbusSsfAccessTokenVerifier ofIssuer(String issuer, SsfHttpClient httpClient,
            SsfOAuth2Settings settings) {
        return new NimbusSsfAccessTokenVerifier(issuer,
                SsfAuthorizationServerMetadata.jwkSetUri(issuer, httpClient, settings), httpClient, settings);
    }

    /**
     * @return the claims of the token as Nimbus has them in JSON: {@code aud} a string or
     * a list, {@code exp} a number; {@code null} if the token is not a good one of the
     * issuer
     * @throws IllegalStateException if the keys of the issuer could not be read
     */
    @Override
    public Map<String, Object> verify(String token) {
        try {
            return this.processor.process(token, null).toJSONObject();
        }
        catch (ParseException | BadJOSEException ex) {
            return null;
        }
        catch (RateLimitReachedException ex) {
            // the token names a key that is not among the keys, which were read again a
            // moment ago for a token like it: a bad token, and no authorization server
            // that is away
            return null;
        }
        catch (JOSEException ex) {
            // not the token's fault: the keys could not be read
            // by its type: what Nimbus says of keys it could not read quotes what the
            // HTTP client said, which may quote the URL
            throw new IllegalStateException("The keys of the issuer could not be read: " + SsfUris.reasonOf(ex), ex);
        }
    }

    private static Resource read(SsfHttpClient httpClient, URL url) throws IOException {
        try {
            SsfHttpResponse response = httpClient.execute(SsfHttpRequest.get(url.toURI()));
            if (!response.isSuccessful()) {
                throw new SsfHttpException("The JWK Set endpoint answered with status " + response.status());
            }
            return new Resource(response.body(), response.header("Content-Type"));
        }
        catch (URISyntaxException ex) {
            throw new IOException(ex);
        }
    }

}
