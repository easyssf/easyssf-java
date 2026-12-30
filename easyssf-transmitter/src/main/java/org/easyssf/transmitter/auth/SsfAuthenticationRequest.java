package org.easyssf.transmitter.auth;

import java.net.URI;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;

/**
 * A request to a transmitter, as far as it tells who is calling: the credentials in its
 * headers, and what credentials that are bound to their holder are checked against, the
 * method and URL of the request (DPoP, RFC 9449) and the certificate of the TLS client
 * (RFC 8705).
 */
public final class SsfAuthenticationRequest {

    /**
     * The header with the credentials.
     */
    public static final String AUTHORIZATION = "Authorization";

    private final String issuer;

    private final String method;

    private final URI uri;

    private final Map<String, String> headers;

    private final X509Certificate clientCertificate;

    private SsfAuthenticationRequest(Builder builder) {
        this.issuer = builder.issuer;
        this.method = builder.method;
        this.uri = (builder.uri != null) ? builder.uri : URI.create(builder.issuer);
        this.headers = Collections.unmodifiableMap(builder.headers);
        this.clientCertificate = builder.clientCertificate;
    }

    /**
     * @param issuer the issuer of the transmitter that is called: credentials for one
     * transmitter are not credentials for another
     */
    public static Builder builder(String issuer) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        return new Builder(issuer);
    }

    /**
     * A request of which nothing but its {@code Authorization} header is known, for tests
     * and for callers that have no HTTP request: a {@code GET} of the issuer.
     * @param authorizationHeader the header, {@code null} if the request has none
     */
    public static SsfAuthenticationRequest of(String issuer, String authorizationHeader) {
        return builder(issuer).header(AUTHORIZATION, authorizationHeader).build();
    }

    /**
     * @return the issuer of the transmitter that is called
     */
    public String issuer() {
        return this.issuer;
    }

    /**
     * @return the HTTP method
     */
    public String method() {
        return this.method;
    }

    /**
     * @return the URL as the receiver called it
     */
    public URI uri() {
        return this.uri;
    }

    /**
     * @return the headers of the request, looked up without regard to case; a header with
     * several values has the first
     */
    public Map<String, String> headers() {
        return this.headers;
    }

    /**
     * @return the header of that name, {@code null} if the request has none
     */
    public String header(String name) {
        return this.headers.get(name);
    }

    /**
     * @return the {@code Authorization} header, {@code null} if the request has none
     */
    public String authorization() {
        return header(AUTHORIZATION);
    }

    /**
     * @return the certificate the receiver presented in the TLS handshake, {@code null}
     * if it presented none or whatever serves HTTP does not know
     */
    public X509Certificate clientCertificate() {
        return this.clientCertificate;
    }

    @Override
    public String toString() {
        // never the credentials, nor the query of the URL, where a token may be
        return "SsfAuthenticationRequest[issuer=" + SsfUris.forMessage(this.issuer) + ", method=" + this.method
                + ", uri=" + SsfUris.forMessage(this.uri) + ", headers=" + this.headers.keySet()
                + ", clientCertificate=" + (this.clientCertificate != null) + "]";
    }

    public static final class Builder {

        private final String issuer;

        private String method = "GET";

        private URI uri;

        private final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

        private X509Certificate clientCertificate;

        private Builder(String issuer) {
            this.issuer = issuer;
        }

        /**
         * @param method the HTTP method, {@code GET} by default
         */
        public Builder method(String method) {
            SsfAssert.hasText(method, "method must not be empty");
            this.method = method;
            return this;
        }

        /**
         * @param uri the URL as the receiver called it; the issuer by default
         */
        public Builder uri(URI uri) {
            SsfAssert.notNull(uri, "uri must not be null");
            this.uri = uri;
            return this;
        }

        /**
         * Adds a header, unless there is one of that name already or the value is
         * {@code null}.
         */
        public Builder header(String name, String value) {
            SsfAssert.hasText(name, "name must not be empty");
            if (value != null) {
                this.headers.putIfAbsent(name, value);
            }
            return this;
        }

        /**
         * Adds headers, see {@link #header(String, String)}.
         */
        public Builder headers(Map<String, String> headers) {
            SsfAssert.notNull(headers, "headers must not be null");
            headers.forEach((name, value) -> {
                if (name != null) {
                    header(name, value);
                }
            });
            return this;
        }

        /**
         * @param clientCertificate the certificate the receiver presented in the TLS
         * handshake, {@code null} for none
         */
        public Builder clientCertificate(X509Certificate clientCertificate) {
            this.clientCertificate = clientCertificate;
            return this;
        }

        public SsfAuthenticationRequest build() {
            return new SsfAuthenticationRequest(this);
        }

    }

}
