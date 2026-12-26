package org.easyssf.transmitter.delivery.push;

import java.net.http.HttpClient;
import java.time.Duration;

import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.support.SsfAssert;

/**
 * Pushes SETs with the HTTP client of the JDK, through a {@link JdkSsfHttpClient} that
 * reads no more of a response than a maximum and ends a response that takes too long,
 * body included.
 */
public class JdkSsfSetPusher extends SsfHttpSetPusher {

    /**
     * How much of the answer of a receiver is read by default, in bytes: 64 KiB, far
     * above what the JSON object of RFC 8935, section 2.3 takes.
     */
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 64 * 1024;

    private final JdkSsfHttpClient client;

    public JdkSsfSetPusher() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    /**
     * @param httpClient the client to push with, which decides what TLS certificates of
     * receivers are trusted
     */
    public JdkSsfSetPusher(HttpClient httpClient) {
        this(client(httpClient));
    }

    private JdkSsfSetPusher(JdkSsfHttpClient client) {
        super(client);
        this.client = client;
    }

    private static JdkSsfHttpClient client(HttpClient httpClient) {
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        // the timeout is the one of each push, see setTimeout
        JdkSsfHttpClient client = new JdkSsfHttpClient(httpClient, Duration.ofSeconds(10));
        client.setMaxResponseSize(DEFAULT_MAX_RESPONSE_SIZE);
        return client;
    }

    /**
     * Sets how much of the answer of a receiver is read,
     * {@value #DEFAULT_MAX_RESPONSE_SIZE} bytes by default. The receiver names the
     * endpoint and so chooses what answers: the transmitter never buffers a response of a
     * size the receiver chooses. A push that is answered with more has failed and is
     * tried again, whatever the status of the answer was.
     * @param maxResponseSize the largest response body read, in bytes
     */
    public void setMaxResponseSize(int maxResponseSize) {
        SsfAssert.isTrue(maxResponseSize > 0, "maxResponseSize must be positive");
        this.client.setMaxResponseSize(maxResponseSize);
    }

}
