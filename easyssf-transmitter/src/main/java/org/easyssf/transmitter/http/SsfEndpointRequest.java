package org.easyssf.transmitter.http;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * An HTTP request to the transmitter, as much of it as the protocol looks at.
 *
 * @param method the HTTP method
 * @param path the path of the request URL
 * @param query the query parameters
 * @param authorization the {@code Authorization} header, {@code null} if absent
 * @param body the request body, {@code null} if there is none
 */
public record SsfEndpointRequest(String method, String path, Map<String, String> query, String authorization,
        String body) {

    public SsfEndpointRequest {
        SsfAssert.hasText(method, "method must not be empty");
        SsfAssert.hasText(path, "path must not be empty");
        query = SsfCollections.copyOf((query != null) ? query : Map.of());
    }

    /**
     * @param rawQuery the query of a request URL, not decoded, may be {@code null}
     * @return its parameters; of a parameter that is repeated the first value
     */
    public static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> query = new LinkedHashMap<>();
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
