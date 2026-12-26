package org.easyssf.receiver.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;

import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class JdkSsfHttpClientTests {

    private static final TestTransmitter transmitter = new TestTransmitter();

    private final JdkSsfHttpClient httpClient = new JdkSsfHttpClient();

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
    }

    @Test
    void returnsResponseWhateverItsStatus() throws Exception {
        SsfHttpResponse found = this.httpClient.execute(SsfHttpRequest.get(URI.create(transmitter.jwksUri())));
        assertThat(found.status()).isEqualTo(200);
        assertThat(found.isSuccessful()).isTrue();
        assertThat(found.header("content-type")).isEqualTo("application/json");
        assertThat(found.body()).contains("\"keys\"");

        SsfHttpResponse missing = this.httpClient.execute(SsfHttpRequest.get(URI.create(transmitter.issuer() + "/x")));
        assertThat(missing.status()).isEqualTo(401);
        assertThat(missing.isSuccessful()).isFalse();
    }

    /**
     * The timeout is for the response as a whole: a server that sends the head of its
     * response at once and the body late, or never, does not hold the caller up.
     */
    @Test
    void timeoutBoundsTheBodyOfTheResponseAsWellAsItsHead() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.US_ASCII);
        String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n";
        try (OneResponseServer late = new OneResponseServer(head, body, Duration.ofSeconds(5));
                OneResponseServer slow = new OneResponseServer(head, body, Duration.ofMillis(200))) {
            JdkSsfHttpClient client = new JdkSsfHttpClient(Duration.ofSeconds(5), Duration.ofSeconds(5));
            long started = System.nanoTime();
            // the timeout of the request
            assertThatIOException()
                .isThrownBy(() -> client.execute(SsfHttpRequest.get(late.uri()).withTimeout(Duration.ofMillis(500))))
                .withMessageContaining("500 ms");
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
            // the timeout of the client
            JdkSsfHttpClient impatient = new JdkSsfHttpClient(Duration.ofSeconds(5), Duration.ofMillis(500));
            started = System.nanoTime();
            assertThatIOException().isThrownBy(() -> impatient.execute(SsfHttpRequest.get(late.uri())));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
            // a body that comes in time is read
            assertThat(client.execute(SsfHttpRequest.get(slow.uri()).withTimeout(Duration.ofSeconds(3))).body())
                .isEqualTo("{}");
        }
    }

    /**
     * The timeout holds when the common pool is busy: applications share it with parallel
     * streams and blocking work, and a timer that waits for one of its threads lets the
     * late body through.
     */
    @Test
    void timeoutOfTheBodyDoesNotWaitForTheCommonPool() throws Exception {
        byte[] body = "{}".getBytes(StandardCharsets.US_ASCII);
        String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n";
        int workers = Math.max(1, ForkJoinPool.getCommonPoolParallelism());
        CountDownLatch occupied = new CountDownLatch(workers);
        CountDownLatch release = new CountDownLatch(1);
        try (OneResponseServer late = new OneResponseServer(head, body, Duration.ofSeconds(3))) {
            for (int i = 0; i < workers; i++) {
                ForkJoinPool.commonPool().execute(() -> {
                    occupied.countDown();
                    try {
                        release.await();
                    }
                    catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertThat(occupied.await(10, TimeUnit.SECONDS)).isTrue();
            long started = System.nanoTime();
            assertThatIOException().isThrownBy(
                    () -> this.httpClient.execute(SsfHttpRequest.get(late.uri()).withTimeout(Duration.ofMillis(500))))
                .isInstanceOf(HttpTimeoutException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        }
        finally {
            release.countDown();
        }
    }

    /**
     * A failure that is not a timeout is not reported as one, however short the timeout:
     * monitoring and the logs are to name the response that is too large.
     */
    @Test
    void failureCloseToTheEndOfTheTimeoutIsNotTakenForATimeout() throws Exception {
        byte[] body = new byte[1000];
        Arrays.fill(body, (byte) 'x');
        try (OneResponseServer declared = new OneResponseServer(
                "HTTP/1.1 200 OK\r\nContent-Length: 1000\r\nConnection: close\r\n\r\n", body);
                OneResponseServer chunked = new OneResponseServer(
                        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n", chunk(body))) {
            this.httpClient.setMaxResponseSize(999);
            // the first request of the JVM takes longer than the ones after it
            this.httpClient.execute(SsfHttpRequest.get(URI.create(transmitter.jwksUri())));
            for (OneResponseServer server : List.of(declared, chunked)) {
                assertThatIOException()
                    .isThrownBy(() -> this.httpClient
                        .execute(SsfHttpRequest.get(server.uri()).withTimeout(Duration.ofMillis(100))))
                    .isNotInstanceOf(HttpTimeoutException.class)
                    .withMessageContaining("larger than the 999 bytes accepted");
            }
        }
    }

    @Test
    void cutsOffResponseLargerThanTheMaximum() throws Exception {
        byte[] body = new byte[1000];
        Arrays.fill(body, (byte) 'x');
        // a response that declares its length is refused before it is read, one without
        // (chunked) is cut off while it is read
        try (OneResponseServer declared = new OneResponseServer("HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/plain; charset=UTF-8\r\nContent-Length: 1000\r\nConnection: close\r\n\r\n", body);
                OneResponseServer chunked = new OneResponseServer(
                        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n", chunk(body))) {
            this.httpClient.setMaxResponseSize(999);
            assertThatIOException().isThrownBy(() -> this.httpClient.execute(SsfHttpRequest.get(declared.uri())))
                .withMessageContaining("larger than the 999 bytes accepted");
            assertThatIOException().isThrownBy(() -> this.httpClient.execute(SsfHttpRequest.get(chunked.uri())))
                .withMessageContaining("larger than the 999 bytes accepted");

            this.httpClient.setMaxResponseSize(1000);
            assertThat(this.httpClient.execute(SsfHttpRequest.get(declared.uri())).body())
                .isEqualTo(new String(body, StandardCharsets.UTF_8));
            assertThat(this.httpClient.execute(SsfHttpRequest.get(chunked.uri())).body()).hasSize(1000);
        }
    }

    private static byte[] chunk(byte[] body) {
        byte[] head = (Integer.toHexString(body.length) + "\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] tail = "\r\n0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        byte[] chunked = new byte[head.length + body.length + tail.length];
        System.arraycopy(head, 0, chunked, 0, head.length);
        System.arraycopy(body, 0, chunked, head.length, body.length);
        System.arraycopy(tail, 0, chunked, head.length + body.length, tail.length);
        return chunked;
    }

    /**
     * Answers every request with the same response; the module path of the tests has no
     * {@code jdk.httpserver}.
     */
    private static final class OneResponseServer implements AutoCloseable {

        private final ServerSocket socket;

        private final Thread thread;

        OneResponseServer(String head, byte[] body) throws IOException {
            this(head, body, Duration.ZERO);
        }

        /**
         * @param bodyDelay how long the server waits between the head of the response and
         * its body
         */
        OneResponseServer(String head, byte[] body, Duration bodyDelay) throws IOException {
            this.socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            this.thread = Thread.ofVirtual().start(() -> {
                while (!this.socket.isClosed()) {
                    try (Socket connection = this.socket.accept()) {
                        InputStream in = connection.getInputStream();
                        // the request ends with an empty line
                        int last = 0;
                        for (int c = in.read(); c != -1; c = in.read()) {
                            if (c == '\n' && last == '\n') {
                                break;
                            }
                            if (c != '\r') {
                                last = c;
                            }
                        }
                        OutputStream out = connection.getOutputStream();
                        out.write(head.getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        if (bodyDelay.isPositive()) {
                            Thread.sleep(bodyDelay);
                        }
                        out.write(body);
                        out.flush();
                    }
                    catch (IOException ex) {
                        // closed, or the client went away
                    }
                    catch (InterruptedException ex) {
                        return;
                    }
                }
            });
        }

        URI uri() {
            return URI.create("http://127.0.0.1:" + this.socket.getLocalPort() + "/");
        }

        @Override
        public void close() throws IOException {
            this.socket.close();
            this.thread.interrupt();
        }

    }

    @Test
    void responseBodiesAreBoundedByDefault() {
        assertThat(this.httpClient.getMaxResponseSize()).isEqualTo(4L * 1024 * 1024);
        assertThatIllegalArgumentException().isThrownBy(() -> this.httpClient.setMaxResponseSize(0));
    }

    @Test
    void sendsUserAgentOfTheJdkByDefault() throws Exception {
        this.httpClient.execute(SsfHttpRequest.get(URI.create(transmitter.jwksUri())));
        assertThat(transmitter.lastUserAgent()).startsWith("Java-http-client/");
        assertThat(this.httpClient.getUserAgent()).isNull();
    }

    @Test
    void sendsConfiguredUserAgent() throws Exception {
        this.httpClient.setUserAgent("my-receiver/1.0");
        this.httpClient.execute(SsfHttpRequest.get(URI.create(transmitter.jwksUri())));
        assertThat(transmitter.lastUserAgent()).isEqualTo("my-receiver/1.0");

        this.httpClient.setUserAgent(" ");
        this.httpClient.execute(SsfHttpRequest.get(URI.create(transmitter.jwksUri())));
        assertThat(transmitter.lastUserAgent()).startsWith("Java-http-client/");
    }

    @Test
    void userAgentOfTheRequestTakesPrecedence() throws Exception {
        this.httpClient.setUserAgent("my-receiver/1.0");
        this.httpClient
            .execute(SsfHttpRequest.get(URI.create(transmitter.jwksUri())).withHeader("user-agent", "special/2.0"));
        assertThat(transmitter.lastUserAgent()).isEqualTo("special/2.0");
    }

}
