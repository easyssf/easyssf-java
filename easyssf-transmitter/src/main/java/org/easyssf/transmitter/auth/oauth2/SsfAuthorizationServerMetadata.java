package org.easyssf.transmitter.auth.oauth2;

import java.io.IOException;
import java.net.URI;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Reads the metadata of an authorization server: OpenID Connect Discovery 1.0, section 4,
 * the same document at the place RFC 8414, section 5 names for an issuer with a path, or
 * RFC 8414, section 3. Every URL that is called, and the one the metadata names for the
 * keys, has to be one the {@link SsfOAuth2Settings#allowsUrl(URI) settings allow}: an
 * integration that has a JWT verification of its own finds the keys with this, so that it
 * calls an authorization server where the library would and nowhere else.
 */
public final class SsfAuthorizationServerMetadata {

    private SsfAuthorizationServerMetadata() {
    }

    /**
     * Where the keys of an authorization server are, as its metadata says
     * ({@code jwks_uri}).
     * @param issuer the issuer of the authorization server
     * @param httpClient reads the metadata
     * @param settings say which {@code http} URLs may be called
     * @throws IllegalArgumentException if the metadata of the issuer is at no URL that
     * may be called, see {@link #mayBeRead(String, SsfOAuth2Settings)}
     * @throws IllegalStateException if the metadata cannot be read, is not of the issuer
     * (RFC 8414, section 3.3), names no keys or names them at a URL that may not be
     * called
     */
    public static URI jwkSetUri(String issuer, SsfHttpClient httpClient, SsfOAuth2Settings settings) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        SsfAssert.notNull(settings, "settings must not be null");
        SsfAssert.isTrue(mayBeRead(issuer, settings), "issuer must be an https URL, or an http URL of "
                + "a loopback address or one that is allowed for development");
        List<String> failures = new ArrayList<>();
        for (URI location : locations(issuer)) {
            // each of them: RFC 8414 puts the document at the root of the host, where a
            // pattern that allows the issuer for development may not reach
            if (!settings.allowsUrl(location)) {
                failures.add(SsfUris.forMessage(location) + ": not https, and not allowed for development");
                continue;
            }
            try {
                SsfHttpResponse response = httpClient.execute(SsfHttpRequest.get(location));
                if (!response.isSuccessful()) {
                    failures.add(SsfUris.forMessage(location) + ": HTTP " + response.status());
                    continue;
                }
                Map<String, Object> metadata = JSONObjectUtils.parse(response.body());
                if (!issuer.equals(metadata.get("issuer"))) {
                    throw new IllegalStateException("The metadata at " + SsfUris.forMessage(location)
                            + " is of another issuer than " + SsfUris.forMessage(issuer));
                }
                if (!(metadata.get("jwks_uri") instanceof String jwksUri)) {
                    throw new IllegalStateException(
                            "The metadata at " + SsfUris.forMessage(location) + " names no jwks_uri");
                }
                URI keys;
                try {
                    keys = URI.create(jwksUri);
                }
                catch (IllegalArgumentException ex) {
                    keys = null;
                }
                if (keys == null || !settings.allowsUrl(keys)) {
                    throw new IllegalStateException("The jwks_uri of the metadata at " + SsfUris.forMessage(location)
                            + " cannot be used: it has to be an https URL, or an http URL of a loopback address "
                            + "or one that is allowed for development");
                }
                return keys;
            }
            catch (IOException | ParseException ex) {
                failures.add(SsfUris.forMessage(location) + ": " + SsfUris.reasonOf(ex));
            }
        }
        throw new IllegalStateException(
                "The metadata of " + SsfUris.forMessage(issuer) + " could not be read: " + failures);
    }

    /**
     * Whether the metadata of an issuer may be read: one of the URLs it is at is one the
     * settings allow. The issuer itself is not called and not asked about: one without a
     * path, {@code http://keycloak:8080}, does not fit a pattern such as
     * {@code http://keycloak:8080/*}, which its metadata does.
     * @param issuer the issuer of the authorization server
     * @param settings say which {@code http} URLs may be called
     */
    public static boolean mayBeRead(String issuer, SsfOAuth2Settings settings) {
        SsfAssert.notNull(settings, "settings must not be null");
        if (issuer == null || issuer.isBlank()) {
            return false;
        }
        try {
            return locations(issuer).stream().anyMatch(settings::allowsUrl);
        }
        catch (IllegalArgumentException ex) {
            // no URL
            return false;
        }
    }

    /**
     * Checks that an issuer is one whose metadata has a place: RFC 8414, section 2 has
     * the issuer of an authorization server as a URL with a host and without a query or a
     * fragment. {@code https:/login.example/realm}, with one slash, has no host, and the
     * locations made of it would be ones of a host that is not there. Whether the
     * metadata may be called is another question, see
     * {@link #mayBeRead(String, SsfOAuth2Settings)}, which is {@code false} for such an
     * issuer as well: ask this first to say what is wrong with it.
     * @param issuer the issuer of the authorization server
     * @return the issuer as a URI
     * @throws IllegalArgumentException if the issuer is no such URL, with what it lacks
     */
    public static URI checkIssuer(String issuer) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        URI uri;
        try {
            uri = URI.create(issuer);
        }
        catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("The issuer " + SsfUris.forMessage(issuer) + " is no URL");
        }
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
            throw new IllegalArgumentException("The issuer " + SsfUris.forMessage(issuer) + " is no https URL");
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("The issuer " + SsfUris.forMessage(issuer)
                    + " is no URL of an authorization server: it needs a host, as in https://host/path");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("The issuer " + SsfUris.forMessage(issuer)
                    + " is no URL of an authorization server: it may have no query and no fragment");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("The issuer " + SsfUris.forMessage(issuer)
                    + " is no URL of an authorization server: it may have no user information");
        }
        return uri;
    }

    private static List<URI> locations(String issuer) {
        URI uri = checkIssuer(issuer);
        String base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
        String origin = uri.getScheme() + "://" + uri.getRawAuthority();
        String path = (uri.getRawPath() != null && !uri.getRawPath().equals("/")) ? uri.getRawPath() : "";
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        // OpenID Connect Discovery 1.0, section 4; then the same document where RFC
        // 8414, section 5 has an authorization server with a path put it for clients
        // that know it by that name; then RFC 8414, section 3
        Set<URI> locations = new LinkedHashSet<>();
        locations.add(URI.create(base + "/.well-known/openid-configuration"));
        locations.add(URI.create(origin + "/.well-known/openid-configuration" + path));
        locations.add(URI.create(origin + "/.well-known/oauth-authorization-server" + path));
        return List.copyOf(locations);
    }

}
