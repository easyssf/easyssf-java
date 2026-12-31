package org.easyssf.transmitter.delivery.push;

import java.io.IOException;
import java.net.URI;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;

import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Pushes SETs (RFC 8935) with an {@link SsfHttpClient}: the one of the JDK, see
 * {@link JdkSsfSetPusher}, or the HTTP client of a framework behind that interface.
 *
 * <p>
 * The receiver names its push endpoint and so chooses what answers. How long a response
 * may take and how large it may be is the client's to limit, as
 * {@link org.easyssf.core.http.JdkSsfHttpClient} does: a response that is too slow or too
 * large is a push that failed, whatever its status was.
 */
public class SsfHttpSetPusher implements SsfSetPusher {

    /**
     * The media type of a pushed SET (RFC 8935, section 2.1).
     */
    public static final String CONTENT_TYPE = SsfDeliveryProtocol.SET_MEDIA_TYPE;

    private static final Duration MAX_RETRY_AFTER = Duration.ofDays(1);

    private final SsfHttpClient httpClient;

    private Duration timeout = Duration.ofSeconds(10);

    private volatile SsfPushAuthorizer authorizer = SsfPushAuthorizer.header();

    /**
     * @param httpClient the client to push with, which decides what TLS certificates of
     * receivers are trusted and how much of a response is read
     */
    public SsfHttpSetPusher(SsfHttpClient httpClient) {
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
     * Sets what sends the pushes of a stream in the way its receiver takes them for
     * authorized, {@link SsfPushAuthorizer#header()} by default.
     */
    public void setAuthorizer(SsfPushAuthorizer authorizer) {
        SsfAssert.notNull(authorizer, "authorizer must not be null");
        this.authorizer = authorizer;
    }

    /**
     * @return what authorizes the pushes of a stream; {@link SsfPushAuthorizer#header()}
     * itself unless another one was set
     */
    public SsfPushAuthorizer getAuthorizer() {
        return this.authorizer;
    }

    /**
     * A push that is for no stream the pusher is told of: the header is sent, and the
     * {@link SsfPushAuthorizer} is not asked.
     */
    @Override
    public Result push(URI endpoint, String authorizationHeader, String encodedSet) {
        SsfHttpRequest request = request(endpoint, encodedSet);
        return push((authorizationHeader != null) ? request.withHeader("Authorization", authorizationHeader) : request,
                this.httpClient::execute);
    }

    @Override
    public Result push(URI endpoint, String encodedSet, SsfPushAuthorizer.Context context) {
        SsfAssert.notNull(context, "context must not be null");
        SsfHttpRequest traced = request(endpoint, encodedSet);
        for (Map.Entry<String, String> header : context.traceHeaders().entrySet()) {
            traced = traced.withHeader(header.getKey(), header.getValue());
        }
        return push(traced, (request) -> this.authorizer.push(request, context, this.httpClient));
    }

    private SsfHttpRequest request(URI endpoint, String encodedSet) {
        return SsfHttpRequest.of("POST", endpoint)
            .withBody(CONTENT_TYPE, encodedSet)
            .withHeader("Accept", "application/json")
            .withTimeout(this.timeout);
    }

    /**
     * Sends a request and says what its answer means for the SET.
     */
    private interface Exchange {

        SsfHttpResponse send(SsfHttpRequest request) throws IOException;

    }

    private Result push(SsfHttpRequest request, Exchange exchange) {
        try {
            SsfHttpResponse response = exchange.send(request);
            if (response == null) {
                return new Result(Outcome.FAILED, 0, "no response", null);
            }
            int status = response.status();
            if (response.isSuccessful()) {
                return Result.accepted(status);
            }
            // RFC 8935, section 2.3: the receiver refuses a SET with 400 and a JSON
            // object; anything else says nothing about the SET
            if (status == 400) {
                Map<String, Object> error = parse(response.body());
                // kept with the entry of the outbox: the error code if it is one that is
                // known, and not the description, which is text of the receiver and may
                // quote the push endpoint with its query or the header of the push
                String code = SsfDeliveryProtocol.knownErrorCode(error.get(SsfDeliveryProtocol.ERR));
                return new Result(Outcome.REFUSED, status,
                        (code != null) ? code : SsfDeliveryProtocol.ERROR_INVALID_REQUEST, null);
            }
            return new Result(Outcome.FAILED, status, "HTTP " + status, null, retryAfter(response));
        }
        catch (IOException ex) {
            if (Thread.currentThread().isInterrupted()) {
                return new Result(Outcome.FAILED, 0, "interrupted", null);
            }
            // kept with the entry of the outbox: an exception of an HTTP client may name
            // the push endpoint with its query, and is named by its type
            return new Result(Outcome.FAILED, 0, SsfUris.reasonOf(ex), null);
        }
        catch (RuntimeException ex) {
            // an HTTP client may fail with an exception that is not checked, and name the
            // endpoint in it as well: the push has failed, and why is said by its type
            return new Result(Outcome.FAILED, 0, ex.getClass().getName(), null);
        }
    }

    /**
     * What a receiver that is busy asks for (RFC 9110, section 10.2.3), with 429 or 503:
     * a number of seconds or a date. A day at most, whatever it says.
     */
    private static Duration retryAfter(SsfHttpResponse response) {
        int status = response.status();
        String value = response.header("Retry-After");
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

}
