package org.easyssf.transmitter.http;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import org.easyssf.core.support.SsfAssert;

/**
 * An HTTP request to a transmitter, as much of it as the protocol looks at.
 *
 * @param method the HTTP method
 * @param uri the URL of the request as the receiver called it, with its scheme and host:
 * the transmitter that is meant is found by its issuer, which may differ by host or by
 * path, and is read off this URL. Behind a proxy that is the URL the proxy was called
 * with.
 * @param authorization the {@code Authorization} header, {@code null} if absent
 * @param body the request body, {@code null} if there is none
 */
public record SsfEndpointRequest(String method, URI uri, String authorization, String body) {

    public SsfEndpointRequest {
        SsfAssert.hasText(method, "method must not be empty");
        SsfAssert.notNull(uri, "uri must not be null");
        SsfAssert.hasText(uri.getRawPath(), "uri must have a path");
        SsfAssert.isTrue(uri.getHost() != null, "uri must have a host");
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

}
