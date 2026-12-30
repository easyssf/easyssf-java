package org.easyssf.transmitter.http;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.auth.SsfAuthenticationRequest;

/**
 * An HTTP request to a transmitter, as much of it as the protocol looks at.
 *
 * @param method the HTTP method
 * @param uri the URL of the request as the receiver called it, with its scheme and host:
 * the transmitter that is meant is found by its issuer, which may differ by host or by
 * path, and is read off this URL. Behind a proxy that is the URL the proxy was called
 * with.
 * @param headers the headers of the request, looked up without regard to case; a header
 * with several values has the first. The protocol reads {@code Authorization}; what
 * authenticates the receiver may read others, {@code DPoP} for example
 * @param body the request body, {@code null} if there is none
 * @param clientCertificate the certificate the receiver presented in the TLS handshake,
 * {@code null} if it presented none or whatever serves HTTP does not know; for access
 * tokens that are bound to it (RFC 8705)
 */
public record SsfEndpointRequest(
        String method,
        URI uri,
        Map<String, String> headers,
        String body,
        X509Certificate clientCertificate
) {

    public SsfEndpointRequest {
        SsfAssert.hasText(method, "method must not be empty");
        SsfAssert.notNull(uri, "uri must not be null");
        SsfAssert.hasText(uri.getRawPath(), "uri must have a path");
        SsfAssert.isTrue(uri.getHost() != null, "uri must have a host");
        Map<String, String> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (headers != null) {
            headers.forEach((name, value) -> {
                if (name != null && value != null) {
                    copy.putIfAbsent(name, value);
                }
            });
        }
        headers = Collections.unmodifiableMap(copy);
    }

    /**
     * A request with no header but {@code Authorization}.
     * @param authorization the {@code Authorization} header, {@code null} if absent
     */
    public SsfEndpointRequest(String method, URI uri, String authorization, String body) {
        this(method, uri,
                (authorization != null) ? Map.of(SsfAuthenticationRequest.AUTHORIZATION, authorization) : Map.of(),
                body, null);
    }

    /**
     * @return the {@code Authorization} header, {@code null} if absent
     */
    public String authorization() {
        return this.headers.get(SsfAuthenticationRequest.AUTHORIZATION);
    }

    /**
     * The path of the request URL, not decoded.
     */
    public String path() {
        return this.uri.getRawPath();
    }

    /**
     * @return the query parameters; of a parameter that is repeated the first value
     */
    public Map<String, String> query() {
        Map<String, String> query = new LinkedHashMap<>();
        String rawQuery = this.uri.getRawQuery();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return query;
        }
        for (String parameter : rawQuery.split("&")) {
            int separator = parameter.indexOf('=');
            String name = (separator >= 0) ? parameter.substring(0, separator) : parameter;
            String value = (separator >= 0) ? parameter.substring(separator + 1) : "";
            query.putIfAbsent(URLDecoder.decode(name, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return query;
    }

    @Override
    public String toString() {
        // never the credentials, nor the body, nor the query of the URL, where a token
        // may be
        return "SsfEndpointRequest[method=" + this.method + ", uri=" + SsfUris.forMessage(this.uri) + ", headers="
                + this.headers.keySet() + "]";
    }

}
