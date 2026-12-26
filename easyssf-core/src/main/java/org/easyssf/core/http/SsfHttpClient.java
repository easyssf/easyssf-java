package org.easyssf.core.http;

import java.io.IOException;

/**
 * Sends HTTP requests to the other side: a receiver to its transmitter (metadata, keys,
 * stream management, poll), a transmitter to the push endpoint of a receiver. All calls
 * go through this interface, implement it to use the HTTP client of your framework.
 *
 * @see JdkSsfHttpClient
 */
@FunctionalInterface
public interface SsfHttpClient {

    /**
     * Sends the request and returns the response, whatever its status.
     * @throws IOException if no response was received
     */
    SsfHttpResponse execute(SsfHttpRequest request) throws IOException;

}
