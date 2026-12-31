package org.easyssf.receiver.transmitter;

import java.net.URI;

import org.easyssf.core.support.SsfUris;

/**
 * What the issuer of a transmitter and the endpoints it publishes must look like. SSF
 * requires {@code https} and an issuer without query or fragment. Loopback addresses
 * ({@code localhost}, {@code 127.0.0.1}, {@code ::1}) may use {@code http}, so that a
 * transmitter on the developer's machine works; {@link #allowInsecureHttp()} extends that
 * to every host, for test setups only.
 *
 * @param allowInsecureHttp whether {@code http} is accepted for hosts other than loopback
 */
public record SsfTransmitterUriPolicy(boolean allowInsecureHttp) {

    /**
     * {@code https}, or {@code http} on loopback addresses only.
     */
    public static final SsfTransmitterUriPolicy DEFAULT = new SsfTransmitterUriPolicy(false);

    /**
     * {@code http} on any host as well. For development and test setups only: the
     * metadata of the transmitter decides where keys come from, and without TLS anyone on
     * the path can change it.
     */
    public static final SsfTransmitterUriPolicy INSECURE = new SsfTransmitterUriPolicy(true);

    /**
     * @return whether the URI uses plain {@code http}
     */
    public static boolean isInsecure(URI uri) {
        return uri != null && uri.getScheme() != null && "http".equalsIgnoreCase(uri.getScheme());
    }

    /**
     * @param issuer the issuer of the transmitter
     * @return the issuer as a URI
     * @throws IllegalArgumentException if the issuer is not acceptable
     */
    public URI checkIssuer(String issuer) {
        URI uri = parse(issuer, "Transmitter issuer");
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new RefusedUrlException("Transmitter issuer must not have a query or fragment");
        }
        if (uri.getRawUserInfo() != null) {
            // an issuer names a transmitter, it is the iss of its SETs: nothing to log
            // in with
            throw new RefusedUrlException("Transmitter issuer must not have user information");
        }
        checkScheme(uri, "Transmitter issuer");
        return uri;
    }

    /**
     * @param uri an endpoint of the transmitter: its metadata, JWK Set, stream management
     * or poll endpoint
     * @param description what the endpoint is, for the message of the exception
     * @throws IllegalArgumentException if the endpoint is not acceptable
     */
    public void checkEndpoint(URI uri, String description) {
        if (uri == null) {
            throw new RefusedUrlException(description + " must not be null");
        }
        parse(uri.toString(), description);
        if (uri.getRawFragment() != null) {
            throw new RefusedUrlException(description + " must not have a fragment");
        }
        if (uri.getRawUserInfo() != null) {
            // nothing of SSF needs it, RFC 9110, section 4.2.4 deprecates it, and a
            // password in a URL ends up where URLs do
            throw new RefusedUrlException(description + " must not have user information");
        }
        checkScheme(uri, description);
    }

    private URI parse(String value, String description) {
        URI uri;
        try {
            uri = URI.create(value);
        }
        catch (IllegalArgumentException ex) {
            // without the exception of the parser, whose message quotes the value as it
            // is
            throw new RefusedUrlException(description + " is not a valid URI");
        }
        if (uri.getScheme() == null || uri.getRawAuthority() == null || uri.getHost() == null) {
            throw new RefusedUrlException(description + " must be an absolute URI with a host");
        }
        return uri;
    }

    private void checkScheme(URI uri, String description) {
        String scheme = uri.getScheme().toLowerCase();
        if ("https".equals(scheme)) {
            return;
        }
        if ("http".equals(scheme) && (this.allowInsecureHttp || isLoopback(uri))) {
            return;
        }
        throw new RefusedUrlException(description + " must use https");
    }

    /**
     * @return whether the host of the URI is a loopback address: {@code localhost} and
     * names under it (RFC 6761, section 6.3), an IPv4 address in {@code 127.0.0.0/8} (RFC
     * 1122, section 3.2.1.3) or the IPv6 loopback address {@code ::1}, also as the
     * IPv4-mapped {@code ::ffff:127.0.0.1}. A host name that merely starts with
     * {@code 127.} is not: it resolves wherever its owner points it.
     */
    public static boolean isLoopback(URI uri) {
        return SsfUris.isLoopback(uri);
    }

    /**
     * A URL the policy refuses, said by the policy: an exception of easyssf, so that what
     * it says is shown where a message is stored, see
     * {@link SsfUris#reasonOf(Throwable)}. It never names the URL.
     */
    private static final class RefusedUrlException extends IllegalArgumentException {

        private static final long serialVersionUID = 1L;

        RefusedUrlException(String message) {
            super(message);
        }

    }

}
