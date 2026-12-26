package org.easyssf.transmitter.spring.boot;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.SsfTransmitter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The endpoints of a transmitter in an application secured with Spring Security, whose
 * issuer has a path: what a receiver reaches, and what stays with the application.
 */
@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
class SsfTransmitterEndpointsIntegrationTests {

    private static final int PORT = freePort();

    private static final String TOKEN = "acme-token";

    private static final String SESSION_REVOKED = "https://schemas.openid.net/secevent/caep/event-type/session-revoked";

    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired
    private SsfTransmitter transmitter;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        // the application is called without TLS here; a transmitter is found by host and
        // path
        registry.add("easyssf.transmitter.issuer", () -> "https://127.0.0.1:" + PORT + "/tenants/acme");
        registry.add("easyssf.transmitter.receivers.acme.access-token", () -> TOKEN);
        registry.add("easyssf.transmitter.receivers.acme.audience", () -> "https://acme.example");
        registry.add("easyssf.transmitter.endpoints.max-request-size", () -> "4KB");
        registry.add("spring.security.user.name", () -> "user");
        registry.add("spring.security.user.password", () -> "password");
    }

    @Test
    void refusesStreamManagementWithoutToken() throws Exception {
        HttpResponse<String> response = send("GET", "/tenants/acme/streams", null, null);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    }

    @Test
    void refusesATokenNoReceiverHas() throws Exception {
        HttpResponse<String> response = send("GET", "/tenants/acme/streams", "Bearer wrong", null);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer error=\"invalid_token\"");
    }

    @Test
    void refusesARequestBodyThatIsTooLarge() throws Exception {
        HttpResponse<String> response = send("POST", "/tenants/acme/streams", "Bearer " + TOKEN,
                "{\"description\":\"" + "x".repeat(5000) + "\"}");
        assertThat(response.statusCode()).isEqualTo(413);
    }

    @Test
    void leavesThePathsOfTheApplicationSecured() throws Exception {
        // an endpoint name below a path that is no issuer: not the transmitter's
        assertThat(send("GET", "/status", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/tenants/other/streams", "Bearer " + TOKEN, null).statusCode()).isEqualTo(401);
        HttpResponse<String> response = send("GET", "/status", basic("user", "password"), null);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("status of the application");
    }

    @Test
    void publishesMetadataAndKeysToAnybody() throws Exception {
        HttpResponse<String> metadata = send("GET", "/.well-known/ssf-configuration/tenants/acme", null, null);
        assertThat(metadata.statusCode()).isEqualTo(200);
        assertThat(metadata.headers().firstValue("Content-Type")).hasValue("application/json");
        assertThat(metadata.body()).contains("\"issuer\":\"https://127.0.0.1:" + PORT + "/tenants/acme\"")
            .contains("/tenants/acme/streams");
        HttpResponse<String> keys = send("GET", "/tenants/acme/jwks", null, null);
        assertThat(keys.statusCode()).isEqualTo(200);
        assertThat(keys.body()).contains("\"keys\"");
        assertThat(send("POST", "/tenants/acme/jwks", null, "{}").statusCode()).isEqualTo(405);
    }

    @Test
    void deliversAnEventOfTheApplicationToAPollingReceiver() throws Exception {
        HttpResponse<String> created = send("POST", "/tenants/acme/streams", "Bearer " + TOKEN,
                "{\"delivery\":{\"method\":\"urn:ietf:rfc:8936\"},\"events_requested\":[\"" + SESSION_REVOKED + "\"]}");
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.body()).contains("\"aud\":[\"https://acme.example\"]");
        String streamId = created.body().replaceAll(".*\"stream_id\":\"([^\"]+)\".*", "$1");

        this.transmitter.publish(
                SsfCaepEvent.of("CaepSessionRevoked", Map.of("reason_admin", Map.of("en", "Logged out"))),
                SsfSubject.from(SsfSubjectIdentifiers.issSub("https://idp.example", "user-1")));

        HttpResponse<String> polled = send("POST", "/tenants/acme/poll/" + streamId, "Bearer " + TOKEN,
                "{\"returnImmediately\":true}");
        assertThat(polled.statusCode()).isEqualTo(200);
        assertThat(polled.body()).contains("\"sets\":{\"").contains("\"moreAvailable\":false");

        assertThat(send("DELETE", "/tenants/acme/streams?stream_id=" + streamId, "Bearer " + TOKEN, null).statusCode())
            .isEqualTo(204);
    }

    private HttpResponse<String> send(String method, String path, String authorization, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + PORT + path))
            .method(method,
                    (body != null) ? HttpRequest.BodyPublishers.ofString(body) : HttpRequest.BodyPublishers.noBody());
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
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

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(ApplicationController.class)
    static class TestApplication {

    }

    @RestController
    static class ApplicationController {

        @GetMapping("/status")
        String status() {
            return "status of the application";
        }

        @GetMapping("/tenants/other/streams")
        String streams() {
            return "streams of the application";
        }

    }

}
