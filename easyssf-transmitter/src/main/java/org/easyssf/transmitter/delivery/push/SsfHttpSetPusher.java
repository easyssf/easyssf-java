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

    @Override
    public Result push(URI endpoint, String authorizationHeader, String encodedSet) {
        SsfHttpRequest request = SsfHttpRequest.of("POST", endpoint)
            .withBody(CONTENT_TYPE, encodedSet)
            .withHeader("Accept", "application/json")
            .withTimeout(this.timeout);
        if (authorizationHeader != null) {
            request = request.withHeader("Authorization", authorizationHeader);
        }
        try {
            SsfHttpResponse response = this.httpClient.execute(request);
            int status = response.status();
            if (response.isSuccessful()) {
                return Result.accepted(status);
            }
            // RFC 8935, section 2.3: the receiver refuses a SET with 400 and a JSON
            // object; anything else says nothing about the SET
            if (status == 400) {
                Map<String, Object> error = parse(response.body());
                return new Result(Outcome.REFUSED, status,
                        (error.get(SsfDeliveryProtocol.ERR) instanceof String err) ? err
                                : SsfDeliveryProtocol.INVALID_REQUEST,
                        (error.get(SsfDeliveryProtocol.DESCRIPTION) instanceof String description) ? description
                                : null);
            }
            return new Result(Outcome.FAILED, status, "HTTP " + status, null, retryAfter(response));
        }
        catch (IOException ex) {
            if (Thread.currentThread().isInterrupted()) {
                return new Result(Outcome.FAILED, 0, "interrupted", null);
            }
            return new Result(Outcome.FAILED, 0, ex.toString(), null);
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
