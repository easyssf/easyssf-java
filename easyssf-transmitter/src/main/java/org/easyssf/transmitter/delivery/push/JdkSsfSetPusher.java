package org.easyssf.transmitter.delivery.push;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.text.ParseException;
import java.time.Duration;
import java.util.Map;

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

    private final HttpClient httpClient;

    private Duration timeout = Duration.ofSeconds(10);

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
     * Sets how long a receiver may take to answer, 10 seconds by default.
     */
    public void setTimeout(Duration timeout) {
        SsfAssert.isTrue(timeout != null && timeout.isPositive(), "timeout must be positive");
        this.timeout = timeout;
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
        try {
            HttpResponse<String> response = this.httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return Result.accepted(status);
            }
            // RFC 8935, section 2.3: the receiver refuses a SET with 400 and a JSON
            // object; anything else says nothing about the SET
            if (status == 400) {
                Map<String, Object> error = parse(response.body());
                return new Result(Outcome.REFUSED, status,
                        (error.get("err") instanceof String err) ? err : "invalid_request",
                        (error.get("description") instanceof String description) ? description : null);
            }
            return new Result(Outcome.FAILED, status, "HTTP " + status, null);
        }
        catch (IOException ex) {
            return new Result(Outcome.FAILED, 0, ex.toString(), null);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Result(Outcome.FAILED, 0, "interrupted", null);
        }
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
