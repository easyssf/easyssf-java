package org.easyssf.transmitter.delivery.push;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.easyssf.core.support.SsfAssert;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Pushes SETs with the HTTP client of the JDK.
 */
public class JdkSsfSetPusher implements SsfSetPusher {

    /**
     * The media type of a pushed SET (RFC 8935, section 2.1).
     */
    public static final String CONTENT_TYPE = "application/secevent+jwt";

    /**
     * How much of the answer of a receiver is read by default, in bytes: 64 KiB, far
     * above what the JSON object of RFC 8935, section 2.4 takes.
     */
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 64 * 1024;

    private static final Duration MAX_RETRY_AFTER = Duration.ofDays(1);

    private final HttpClient httpClient;

    private Duration timeout = Duration.ofSeconds(10);

    private int maxResponseSize = DEFAULT_MAX_RESPONSE_SIZE;

    public JdkSsfSetPusher() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    /**
     * @param httpClient the client to push with, which decides what TLS certificates of
     * receivers are trusted
     */
    public JdkSsfSetPusher(HttpClient httpClient) {
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        this.httpClient = httpClient;
    }

    /**
     * Sets how long a receiver may take to answer, body included, 10 seconds by default.
     */
    public void setTimeout(Duration timeout) {
        SsfAssert.isTrue(timeout != null && timeout.isPositive(), "timeout must be positive");
        this.timeout = timeout;
    }

    /**
     * Sets how much of the answer of a receiver is read,
     * {@value #DEFAULT_MAX_RESPONSE_SIZE} bytes by default. The receiver names the
     * endpoint and so chooses what answers: the transmitter never buffers a response of a
     * size the receiver chooses. A refusal that is longer counts as a refusal without a
     * reason.
     * @param maxResponseSize the largest response body read, in bytes
     */
    public void setMaxResponseSize(int maxResponseSize) {
        SsfAssert.isTrue(maxResponseSize > 0, "maxResponseSize must be positive");
        this.maxResponseSize = maxResponseSize;
    }

    @Override
    public Result push(URI endpoint, String authorizationHeader, String encodedSet) {
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint)
            .timeout(this.timeout)
            .header("Content-Type", CONTENT_TYPE)
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(encodedSet));
        if (authorizationHeader != null) {
            request.header("Authorization", authorizationHeader);
        }
        CompletableFuture<HttpResponse<String>> exchange = this.httpClient.sendAsync(request.build(),
                // RFC 8935, section 2.3: only a 400 has a body that says something, and
                // the receiver chooses how much it sends: no more than the maximum is
                // read of any response, and it is kept of a 400 only
                (response) -> new LimitedBody(this.maxResponseSize, response.statusCode() == 400));
        try {
            // the timeout of the request is over once the head of the response is there;
            // this one covers the body as well
            HttpResponse<String> response = exchange.get(this.timeout.toNanos(), TimeUnit.NANOSECONDS);
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return Result.accepted(status);
            }
            // the receiver refuses a SET with 400 and a JSON object; anything else says
            // nothing about the SET
            if (status == 400) {
                Map<String, Object> error = parse(response.body());
                return new Result(Outcome.REFUSED, status,
                        (error.get("err") instanceof String err) ? err : "invalid_request",
                        (error.get("description") instanceof String description) ? description : null);
            }
            return new Result(Outcome.FAILED, status, "HTTP " + status, null, retryAfter(response));
        }
        catch (ExecutionException ex) {
            Throwable cause = (ex.getCause() != null) ? ex.getCause() : ex;
            return new Result(Outcome.FAILED, 0, cause.toString(), null);
        }
        catch (TimeoutException ex) {
            // ends the exchange and what it still reads
            exchange.cancel(true);
            return new Result(Outcome.FAILED, 0, "no response within " + this.timeout, null);
        }
        catch (InterruptedException ex) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            return new Result(Outcome.FAILED, 0, "interrupted", null);
        }
    }

    /**
     * What a receiver that is busy asks for (RFC 9110, section 10.2.3), with 429 or 503:
     * a number of seconds or a date. A day at most, whatever it says.
     */
    private static Duration retryAfter(HttpResponse<?> response) {
        int status = response.statusCode();
        String value = response.headers().firstValue("Retry-After").orElse(null);
        if ((status != 429 && status != 503) || value == null) {
            return null;
        }
        Duration asked;
        try {
            asked = Duration.ofSeconds(Long.parseLong(value.trim()));
        }
        catch (NumberFormatException ex) {
            try {
                asked = Duration.between(Instant.now(),
                        ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
            }
            catch (DateTimeParseException invalid) {
                return null;
            }
        }
        if (asked.isNegative()) {
            return Duration.ZERO;
        }
        return (asked.compareTo(MAX_RETRY_AFTER) > 0) ? MAX_RETRY_AFTER : asked;
    }

    private static Map<String, Object> parse(String body) {
        try {
            return (body != null && !body.isBlank()) ? JSONObjectUtils.parse(body) : Map.of();
        }
        catch (ParseException ex) {
            return Map.of();
        }
    }

    /**
     * Reads a response body up to a size and lets go of the response when there is more.
     * A body that fits is read to its end, kept or not, so that the connection can be
     * used again. Its result is the body as UTF-8, {@code null} if it was not kept or was
     * too long.
     */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<String> {

        private final int max;

        private final boolean keep;

        private int read;

        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        private final CompletableFuture<String> body = new CompletableFuture<>();

        private Flow.Subscription subscription;

        LimitedBody(int max, boolean keep) {
            this.max = max;
            this.keep = keep;
        }

        @Override
        public CompletionStage<String> getBody() {
            return this.body;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (this.body.isDone()) {
                return;
            }
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > this.max - this.read) {
                    this.subscription.cancel();
                    this.body.complete(null);
                    return;
                }
                this.read += buffer.remaining();
                if (this.keep) {
                    byte[] chunk = new byte[buffer.remaining()];
                    buffer.get(chunk);
                    this.bytes.writeBytes(chunk);
                }
            }
        }

        @Override
        public void onError(Throwable throwable) {
            this.body.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            this.body.complete(this.keep ? this.bytes.toString(StandardCharsets.UTF_8) : null);
        }

    }

}
