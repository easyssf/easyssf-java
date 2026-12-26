package org.easyssf.transmitter.http;

import java.util.Map;

import org.easyssf.core.support.SsfCollections;

/**
 * The answer of the transmitter to an HTTP request.
 *
 * @param status the HTTP status
 * @param headers the response headers
 * @param body the response body, {@code null} for none
 */
public record SsfEndpointResponse(
        int status,
        Map<String, String> headers,
        String body
) {

    /**
     * The media type of every response with a body.
     */
    public static final String CONTENT_TYPE = "application/json";

    public SsfEndpointResponse {
        headers = SsfCollections.copyOf((headers != null) ? headers : Map.of());
    }

    public static SsfEndpointResponse json(int status, String body) {
        return new SsfEndpointResponse(status, Map.of("Content-Type", CONTENT_TYPE, "Cache-Control", "no-store"), body);
    }

    public static SsfEndpointResponse empty(int status) {
        return new SsfEndpointResponse(status, Map.of(), null);
    }

}
