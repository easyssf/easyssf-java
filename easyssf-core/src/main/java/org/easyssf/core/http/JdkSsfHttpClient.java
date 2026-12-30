package org.easyssf.core.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;

/**
 * {@link SsfHttpClient} that uses the HTTP client of the JDK. A response body larger than
 * {@link #setMaxResponseSize the maximum} is not buffered: the call fails as if no
 * response was received.
 */
public class JdkSsfHttpClient implements SsfHttpClient {

    private static final String USER_AGENT = "User-Agent";

    /**
     * Ends the reads of response bodies that take longer than the timeout. A thread of
     * its own, as the time must not depend on a pool the application shares: the common
     * pool that {@code CompletableFuture.delayedExecutor} hands its tasks to may be busy
     * with parallel streams or blocked. The tasks only close a stream; the thread ends
     * when there has been none for a while.
     */
    private static final ScheduledThreadPoolExecutor TIMEOUTS = timeouts();

    private final HttpClient httpClient;

    private final Duration readTimeout;

    private String userAgent;

    private long maxResponseSize = SsfHttpResponse.DEFAULT_MAX_BODY_SIZE;

    public JdkSsfHttpClient() {
        this(Duration.ofSeconds(5), Duration.ofSeconds(5));
    }

    public JdkSsfHttpClient(Duration connectTimeout, Duration readTimeout) {
        this(connectTimeout, readTimeout, null);
    }

    /**
     * A client with a TLS configuration of its own: the trust material to verify the
     * transmitter with and, for mutual TLS, the key material with the client certificate
     * of the receiver. The certificate is presented to every server that asks for one,
     * which is what an authorization server with OAuth 2.0 Mutual-TLS Client
     * Authentication and a transmitter with certificate-bound access tokens do (RFC 8705,
     * sections 2 and 3).
     * @param sslContext the TLS configuration, {@code null} for the default of the JDK
     */
    public JdkSsfHttpClient(Duration connectTimeout, Duration readTimeout, SSLContext sslContext) {
        this(httpClient(connectTimeout, sslContext), readTimeout);
    }

    /**
     * @param httpClient the client to send the requests with
     * @param readTimeout how long to wait for the response to a request, head and body
     */
    public JdkSsfHttpClient(HttpClient httpClient, Duration readTimeout) {
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        SsfAssert.notNull(readTimeout, "readTimeout must not be null");
        this.httpClient = httpClient;
        this.readTimeout = readTimeout;
    }

    private static HttpClient httpClient(Duration connectTimeout, SSLContext sslContext) {
        SsfAssert.notNull(connectTimeout, "connectTimeout must not be null");
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(connectTimeout);
        if (sslContext != null) {
            builder.sslContext(sslContext);
        }
        return builder.build();
    }

    /**
     * Sets the {@code User-Agent} header to send with every request that does not have
     * one itself.
     * @param userAgent the header value, {@code null} or empty to send the default of the
     * JDK ({@code Java-http-client/<version>})
     */
    public void setUserAgent(String userAgent) {
        this.userAgent = (userAgent != null && !userAgent.isBlank()) ? userAgent : null;
    }

    /**
     * The configured {@code User-Agent} header, {@code null} if the default of the JDK is
     * sent.
     */
    public String getUserAgent() {
        return this.userAgent;
    }

    /**
     * Bounds the response bodies, {@link SsfHttpResponse#DEFAULT_MAX_BODY_SIZE 4 MiB} by
     * default. A transmitter that sends more is treated as unavailable: the receiver
     * never buffers a response of a size the transmitter chooses.
     * @param maxResponseSize the largest response body read, in bytes
     */
    public void setMaxResponseSize(long maxResponseSize) {
        SsfAssert.isTrue(maxResponseSize > 0, "maxResponseSize must be positive");
        this.maxResponseSize = maxResponseSize;
    }

    public long getMaxResponseSize() {
        return this.maxResponseSize;
    }

    /**
     * Sets what creates the thread that ends requests which take longer than their
     * timeout, for a framework that manages its threads. The thread is shared by all
     * clients of the JVM, so this is set once for all of them; it counts for the threads
     * that are created from then on. By default a platform daemon thread named
     * {@code easyssf-http-timeout}.
     */
    public static void setTimeoutThreadFactory(ThreadFactory threadFactory) {
        SsfAssert.notNull(threadFactory, "threadFactory must not be null");
        TIMEOUTS.setThreadFactory(threadFactory);
    }

    private static ScheduledThreadPoolExecutor timeouts() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().name("easyssf-http-timeout").daemon().factory());
        // a response that came in time leaves nothing behind in the queue
        executor.setRemoveOnCancelPolicy(true);
        executor.setKeepAliveTime(10, TimeUnit.SECONDS);
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /**
     * Whether the HTTP client of the JDK ended the read of a body for the timeout of the
     * request: newer JDKs (seen with 27) hold the body to it themselves and fail the read
     * with an {@code IOException} whose cause says so.
     */
    private static boolean isTimeout(IOException ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static void closeQuietly(InputStream input) {
        try {
            input.close();
        }
        catch (IOException ex) {
            // the response is given up anyway
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * The timeout, the one of the request or else the read timeout of the client, is for
     * the response as a whole, its head and its body.
     */
    @Override
    public SsfHttpResponse execute(SsfHttpRequest request) throws IOException {
        HttpRequest.BodyPublisher body = (request.body() != null) ? HttpRequest.BodyPublishers.ofString(request.body())
                : HttpRequest.BodyPublishers.noBody();
        Duration timeout = (request.timeout() != null) ? request.timeout() : this.readTimeout;
        long deadline = System.nanoTime() + timeout.toNanos();
        HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri())
            .timeout(timeout)
            .method(request.method(), body);
        request.headers().forEach(builder::header);
        if (this.userAgent != null && request.headers().keySet().stream().noneMatch(USER_AGENT::equalsIgnoreCase)) {
            builder.header(USER_AGENT, this.userAgent);
        }
        try {
            HttpResponse<InputStream> response = this.httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            byte[] bytes;
            InputStream input = response.body();
            // the timeout of the JDK is over once the head of the response is there. The
            // body is read from a stream that waits as long as the server takes: closing
            // it when the time is up ends the read
            AtomicBoolean timedOut = new AtomicBoolean();
            ScheduledFuture<?> timer = TIMEOUTS.schedule(() -> {
                timedOut.set(true);
                closeQuietly(input);
            }, Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            IOException failure = null;
            // closing the stream ends the response early if the body is cut off
            try (input) {
                bytes = SsfHttpResponse.readBody(input,
                        response.headers().firstValueAsLong("Content-Length").orElse(-1), this.maxResponseSize,
                        request.uri());
            }
            catch (IOException ex) {
                // a timeout is a read that the timer here ended, that the JDK ended for
                // the timeout of the request, or that failed when the time was up. Any
                // other failure, a response larger than the maximum for instance, is
                // reported as what it is, however close to the end of the timeout
                if (!timedOut.get() && !isTimeout(ex) && deadline - System.nanoTime() > 0) {
                    throw ex;
                }
                timedOut.set(true);
                failure = ex;
                bytes = null;
            }
            finally {
                timer.cancel(false);
            }
            if (timedOut.get()) {
                // a body the timer cut short reads like one that ended
                HttpTimeoutException timeoutException = new HttpTimeoutException("The response of "
                        + SsfUris.forMessage(request.uri()) + " was not complete within " + timeout.toMillis() + " ms");
                timeoutException.initCause(failure);
                throw timeoutException;
            }
            String contentType = response.headers().firstValue("Content-Type").orElse(null);
            return new SsfHttpResponse(response.statusCode(), response.headers().map(),
                    new String(bytes, SsfHttpResponse.charsetOf(contentType)));
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while calling " + SsfUris.forMessage(request.uri()));
        }
    }

}
