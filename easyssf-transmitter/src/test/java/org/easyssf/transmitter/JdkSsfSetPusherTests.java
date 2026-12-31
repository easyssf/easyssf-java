package org.easyssf.transmitter;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.transmitter.delivery.push.JdkSsfSetPusher;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Outcome;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The pusher against an endpoint that answers what the test says. A receiver names its
 * push endpoint, so the answer is not the transmitter's to trust: neither its size nor
 * the time it takes.
 */
class JdkSsfSetPusherTests {

    private interface Answer {

        void write(HttpExchange exchange) throws IOException;

    }

    private final AtomicReference<Answer> answer = new AtomicReference<>();

    private final AtomicReference<String> contentType = new AtomicReference<>();

    private HttpServer server;

    private URI endpoint;

    private final JdkSsfSetPusher pusher = new JdkSsfSetPusher();

    @BeforeEach
    void start() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        this.server.createContext("/push", (exchange) -> {
            this.contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            exchange.getRequestBody().readAllBytes();
            try (exchange) {
                this.answer.get().write(exchange);
            }
            catch (IOException ex) {
                // the pusher let go of the response
            }
        });
        this.server.start();
        this.endpoint = URI.create("http://127.0.0.1:" + this.server.getAddress().getPort() + "/push");
    }

    @AfterEach
    void stop() {
        this.server.stop(0);
    }

    private static Answer answer(int status, String body) {
        return (exchange) -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, (bytes.length > 0) ? bytes.length : -1);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
        };
    }

    @Test
    void acceptedSetIsAccepted() {
        this.answer.set(answer(202, ""));
        Result result = this.pusher.push(this.endpoint, null, "set");
        assertThat(result.outcome()).isEqualTo(Outcome.ACCEPTED);
        assertThat(this.contentType.get()).isEqualTo(JdkSsfSetPusher.CONTENT_TYPE);
    }

    @Test
    void refusalIsReadWithItsReason() {
        // RFC 8935, section 2.3
        this.answer.set(answer(400, "{\"err\":\"invalid_key\",\"description\":\"Key ID 12345 has been revoked.\"}"));
        Result result = this.pusher.push(this.endpoint, null, "set");
        assertThat(result.outcome()).isEqualTo(Outcome.REFUSED);
        assertThat(result.error()).isEqualTo("invalid_key");
        // the description is text of the receiver and is not kept with the entry
        assertThat(result.description()).isNull();
        // nor is something that is no error code where one belongs, the header of the
        // push it echoes for instance
        this.answer.set(answer(400, "{\"err\":\"push-credential-123\",\"description\":\"POST to "
                + "https://receiver.example/push?key=push-secret refused\"}"));
        Result echoed = this.pusher.push(this.endpoint, "push-credential-123", "set");
        assertThat(echoed.outcome()).isEqualTo(Outcome.REFUSED);
        assertThat(echoed.error()).isEqualTo("invalid_request");
        assertThat(echoed.description()).isNull();
    }

    @Test
    void answerThatIsLongerThanTheMaximumIsAPushThatFailed() {
        this.pusher.setMaxResponseSize(1024);
        // not a refusal: what the receiver said is not read, so the SET is tried again
        this.answer.set(answer(400, "{\"err\":\"invalid_key\",\"description\":\"" + "x".repeat(4096) + "\"}"));
        Result result = this.pusher.push(this.endpoint, null, "set");
        assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(result.status()).isZero();
        assertThat(result.error()).contains("larger than the 1024 bytes accepted");
    }

    @Test
    void responseWithoutAnEndIsNotRead() {
        this.pusher.setMaxResponseSize(1024);
        this.pusher.setTimeout(Duration.ofSeconds(30));
        // a body as long as the receiver likes: the pusher does not wait for its end
        this.answer.set((exchange) -> {
            exchange.sendResponseHeaders(500, 0);
            OutputStream body = exchange.getResponseBody();
            byte[] chunk = new byte[8192];
            while (true) {
                body.write(chunk);
                body.flush();
            }
        });
        long started = System.nanoTime();
        Result result = this.pusher.push(this.endpoint, null, "set");
        assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(result.status()).isZero();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void responseWhoseBodyDoesNotComeFailsWhenTheTimeIsUp() {
        this.pusher.setTimeout(Duration.ofMillis(500));
        // the head at once, the body never: the timeout of the JDK is over by then
        this.answer.set((exchange) -> {
            exchange.sendResponseHeaders(400, 0);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            try {
                Thread.sleep(5000);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        long started = System.nanoTime();
        Result result = this.pusher.push(this.endpoint, null, "set");
        assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(result.status()).isZero();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(4));
    }

    @Test
    void verificationRefusalKeepsTheReceiversInvalidStateCode() {
        this.answer.set(answer(400, "{\"err\":\"invalid_state\"}"));
        Result result = this.pusher.push(this.endpoint, null, "set");
        assertThat(result.outcome()).isEqualTo(Outcome.REFUSED);
        assertThat(result.error()).isEqualTo("invalid_state");
    }

}
