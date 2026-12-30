package org.easyssf.transmitter.settings;

import java.net.URI;
import java.util.Collection;
import java.util.Locale;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;

/**
 * Patterns for the URLs a transmitter may push to. The {@code endpoint_url} of a stream
 * is chosen by its receiver (RFC 8935, section 2), and the transmitter calls it: a
 * pattern says which URLs it is willing to call.
 *
 * <p>
 * A pattern is one of three:
 * <ul>
 * <li>a URL with scheme, host and path, which a push endpoint has to be exactly:
 * {@code https://receiver.example/ssf/push}</li>
 * <li>such a URL without a query, followed by {@code *}, which a push endpoint has to
 * begin with: {@code https://receiver.example/ssf/*}. Scheme, host and port are always
 * the ones of the pattern; there is no wildcard for a part of a host. It is the path that
 * is compared, so the query of the endpoint is whatever the receiver chose</li>
 * <li>a scheme followed by {@code ://*}, for every URL of that scheme: {@code http://*}.
 * It says nothing about where, so it is for development</li>
 * </ul>
 */
public final class SsfPushEndpointPatterns {

    private SsfPushEndpointPatterns() {
    }

    /**
     * @param patterns the patterns
     * @throws IllegalArgumentException if one of them is no pattern
     */
    public static void validate(Collection<String> patterns) {
        SsfAssert.notNull(patterns, "patterns must not be null");
        for (String pattern : patterns) {
            SsfAssert.hasText(pattern, "a push endpoint pattern must not be empty");
            if (anyOfScheme(pattern) != null) {
                continue;
            }
            String url = pattern.endsWith("*") ? pattern.substring(0, pattern.length() - 1) : pattern;
            URI uri;
            try {
                uri = URI.create(url);
            }
            catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("The push endpoint pattern is no URL: " + SsfUris.forMessage(pattern)
                        + " (" + SsfUris.withoutUrlSecrets(ex.getMessage()) + ")");
            }
            SsfAssert.isTrue(
                    !url.contains("*") && uri.getScheme() != null && uri.getHost() != null
                            && uri.getRawUserInfo() == null && uri.getRawFragment() == null && uri.getRawPath() != null
                            && uri.getRawPath().startsWith("/"),
                    "A push endpoint pattern is a URL with scheme, host and path, with * at its end at most, or a "
                            + "scheme followed by ://*: " + SsfUris.forMessage(pattern));
            // what a prefix is compared with is the path of an endpoint, which has no
            // query: a prefix with one would fit no endpoint
            SsfAssert.isTrue(!pattern.endsWith("*") || uri.getRawQuery() == null,
                    "A push endpoint pattern that ends with * has no query, as it is the path an endpoint has to "
                            + "begin with: " + SsfUris.forMessage(pattern));
            // A prefix ending in a dot can still match a name such as .well-known.
            String path = uri.getRawPath();
            SsfAssert.isTrue(!namesAnotherPlace(pattern.endsWith("*") ? path + "x" : path),
                    "The push endpoint pattern has a path that no push endpoint may use: "
                            + SsfUris.forMessage(pattern));
        }
    }

    /**
     * @param pattern a pattern
     * @return the scheme of the pattern, in lower case
     */
    public static String schemeOf(String pattern) {
        String any = anyOfScheme(pattern);
        if (any != null) {
            return any;
        }
        String scheme = URI.create(pattern.endsWith("*") ? pattern.substring(0, pattern.length() - 1) : pattern)
            .getScheme();
        return (scheme != null) ? scheme.toLowerCase(Locale.ROOT) : null;
    }

    /**
     * Whether a path has a segment that a server or a client may read as another place
     * than the path looks like (RFC 3986, section 5.2.4): {@code .} and {@code ..},
     * wherever they are and also at the end, a dot that is percent-encoded, and a
     * backslash, which some take for a slash, as it is or percent-encoded.
     */
    private static boolean namesAnotherPlace(String path) {
        String lowerCase = path.toLowerCase(Locale.ROOT);
        return path.contains("/../") || path.endsWith("/..") || path.contains("/./") || path.endsWith("/.")
                || lowerCase.contains("%2e") || path.contains("\\") || lowerCase.contains("%5c");
    }

    /**
     * @param patterns the patterns, validated
     * @param endpointUrl the push endpoint a stream asks for
     * @return whether the URL fits one of the patterns; {@code false} for no patterns,
     * and for a URL that names another place than it looks like
     */
    public static boolean matches(Collection<String> patterns, URI endpointUrl) {
        SsfAssert.notNull(endpointUrl, "endpointUrl must not be null");
        String path = endpointUrl.getRawPath();
        // nothing that names another place than it looks like
        if (endpointUrl.getScheme() == null || endpointUrl.getHost() == null || endpointUrl.getRawUserInfo() != null
                || path == null || endpointUrl.getRawFragment() != null || namesAnotherPlace(path)) {
            return false;
        }
        String pathAndQuery = path + ((endpointUrl.getRawQuery() != null) ? "?" + endpointUrl.getRawQuery() : "");
        for (String pattern : patterns) {
            String any = anyOfScheme(pattern);
            if (any != null) {
                if (any.equalsIgnoreCase(endpointUrl.getScheme())) {
                    return true;
                }
                continue;
            }
            boolean prefix = pattern.endsWith("*");
            URI allowed = URI.create(prefix ? pattern.substring(0, pattern.length() - 1) : pattern);
            if (!allowed.getScheme().equalsIgnoreCase(endpointUrl.getScheme())
                    || !allowed.getHost().equalsIgnoreCase(endpointUrl.getHost())
                    || port(allowed) != port(endpointUrl)) {
                continue;
            }
            String allowedPath = allowed.getRawPath()
                    + ((allowed.getRawQuery() != null) ? "?" + allowed.getRawQuery() : "");
            if (prefix ? path.startsWith(allowedPath) : pathAndQuery.equals(allowedPath)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return the scheme of a pattern for every URL of a scheme, {@code null} for another
     * pattern
     */
    private static String anyOfScheme(String pattern) {
        if (pattern != null && pattern.endsWith("://*")) {
            String scheme = pattern.substring(0, pattern.length() - 4);
            if (scheme.matches("[A-Za-z][A-Za-z0-9+.-]*")) {
                return scheme.toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static int port(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "http".equalsIgnoreCase(uri.getScheme()) ? 80 : 443;
    }

}
