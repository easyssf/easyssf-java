package org.easyssf.examples.transmitter;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The walk through the README: a receiver finds the transmitter, creates a stream, and
 * fetches the SET of an event the application publishes.
 */
@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
class ExampleTransmitterApplicationTests {

    private static final int PORT = freePort();

    private static final String BASE = "http://localhost:" + PORT;

    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("easyssf.transmitter.issuer", () -> BASE);
        // a database of its own, gone with the test
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    }

    private HttpResponse<String> send(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BASE + path))
            .method(method,
                    (body != null) ? HttpRequest.BodyPublishers.ofString(body) : HttpRequest.BodyPublishers.noBody());
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String member(String json, String name) {
        Matcher matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        assertThat(matcher.find()).as(name + " in " + json).isTrue();
        return matcher.group(1);
    }

    @Test
    void receiverWithoutItsTokenIsTurnedAway() throws Exception {
        assertThat(send("GET", "/streams", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/streams", "wrong", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/streams", "demo-token", null).statusCode()).isEqualTo(200);
    }

    @Test
    void receiverCreatesAStreamAndFetchesTheEventOfAUser() throws Exception {
        HttpResponse<String> metadata = send("GET", "/.well-known/ssf-configuration", null, null);
        assertThat(metadata.statusCode()).isEqualTo(200);
        assertThat(member(metadata.body(), "issuer")).isEqualTo(BASE);
        String streams = URI.create(member(metadata.body(), "configuration_endpoint")).getPath();

        HttpResponse<String> created = send("POST", streams, "demo-token",
                "{\"delivery\":{\"method\":\"urn:ietf:rfc:8936\"},\"events_requested\":"
                        + "[\"https://schemas.openid.net/secevent/caep/event-type/session-revoked\"]}");
        assertThat(created.statusCode()).isEqualTo(201);
        String poll = URI.create(member(created.body(), "endpoint_url")).getPath();

        // the application ends the sessions of a user; a password change is not asked for
        HttpResponse<String> published = send("POST", "/users/alice/revoke-sessions", null, null);
        assertThat(published.statusCode()).isEqualTo(200);
        assertThat(published.body()).contains("session-revoked");
        assertThat(send("POST", "/users/alice/change-password", null, null).body()).contains("\"sets\":[]");

        HttpResponse<String> polled = send("POST", poll, "demo-token", "{}");
        assertThat(polled.statusCode()).isEqualTo(200);
        Matcher set = Pattern.compile("\"sets\"\\s*:\\s*\\{\\s*\"([^\"]+)\"\\s*:\\s*\"([^\"]+)\"")
            .matcher(polled.body());
        assertThat(set.find()).as(polled.body()).isTrue();
        String jti = set.group(1);
        assertThat(published.body()).contains(jti);

        // acknowledged, it is not handed out again
        HttpResponse<String> acknowledged = send("POST", poll, "demo-token", "{\"ack\":[\"" + jti + "\"]}");
        assertThat(acknowledged.body()).contains("\"sets\":{}");

        // and the application says how its transmitter is doing
        HttpResponse<String> health = send("GET", "/actuator/health", null, null);
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).contains("easyssfTransmitter").contains("\"status\":\"UP\"");
        assertThat(send("GET", "/actuator/metrics/easyssf.transmitter.events", null, null).statusCode()).isEqualTo(200);
    }

    private static int freePort() {
        // on the loopback address, where the test connects: a wildcard probe is handed a
        // port something else listens on there, and the test then talks to that
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

}
