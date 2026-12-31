package org.easyssf.core.http;

import java.io.IOException;

/**
 * Sends HTTP requests to the other side: a receiver to its transmitter (metadata, keys,
 * stream management, poll), a transmitter to the push endpoint of a receiver. All calls
 * go through this interface, implement it to use the HTTP client of your framework.
 *
 * <p>
 * An implementation says that no response was received with an {@link IOException}. The
 * library calls {@link #send(SsfHttpRequest)}, which takes an exception that is not
 * checked for the same, as the HTTP clients of some frameworks throw nothing else.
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

    /**
     * Sends the request as {@link #execute(SsfHttpRequest)} does, and takes an exception
     * that is not checked for a response that was not received. What calls the other side
     * tells a call that failed, which is tried again, from an answer that is wrong by the
     * {@link IOException}; an HTTP client that fails with a {@code RuntimeException}
     * would otherwise pass for neither. The exception of the client is named by its type
     * and is no cause of what is thrown: its message may quote the URL that was called.
     * An implementation that has something to say throws an {@link SsfHttpException} from
     * {@code execute}.
     * @throws IOException if no response was received
     */
    default SsfHttpResponse send(SsfHttpRequest request) throws IOException {
        try {
            return execute(request);
        }
        catch (RuntimeException ex) {
            // the type and never the words, whatever the type: an implementation may
            // throw an exception of easyssf with words of its own
            throw new SsfHttpException("The request failed: " + ex.getClass().getName());
        }
    }

}
