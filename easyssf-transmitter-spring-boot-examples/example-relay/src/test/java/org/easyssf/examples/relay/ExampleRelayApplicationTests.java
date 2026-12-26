package org.easyssf.examples.relay;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.sun.net.httpserver.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The application between a transmitter and a receiver: a {@link TestTransmitter} plays
 * the identity provider and pushes SETs to it, and the test plays a service behind it,
 * which has a stream at the application and polls it.
 */
@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
class ExampleRelayApplicationTests {

    private static final int PORT = freePort();

    private static final String BASE = "http://localhost:" + PORT;

    private static final String SERVICE_TOKEN = "example-resource-server-token";

    private static final String SESSION_REVOKED = "https://schemas.openid.net/secevent/caep/event-type/session-revoked";

    private static final TestTransmitter identityProvider = new TestTransmitter();

    private static HttpServer openIdMetadata;

    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("easyssf.transmitter.issuer", () -> BASE);
        // upstream is the test transmitter, which is no OpenID provider. Nobody logs in
        // here, but the client reads the metadata of its provider when it starts
        registry.add("spring.security.oauth2.client.provider.example.issuer-uri", () -> openIdProvider());
        registry.add("easyssf.receiver.transmitter-issuer", identityProvider::issuer);
        registry.add("easyssf.receiver.oauth2.token-uri", identityProvider::tokenUri);
        registry.add("easyssf.receiver.oauth2.client-id", () -> TestTransmitter.CLIENT_ID);
        registry.add("easyssf.receiver.oauth2.client-secret", () -> TestTransmitter.CLIENT_SECRET);
        registry.add("easyssf.receiver.push.delivery-endpoint-url", () -> BASE + "/ssf/push");
    }

    @AfterAll
    static void stopIdentityProvider() {
        identityProvider.close();
        if (openIdMetadata != null) {
            openIdMetadata.stop(0);
        }
    }

    /**
     * Serves the OpenID Connect metadata of an issuer, and nothing else of a provider.
     */
    private static String openIdProvider() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            String issuer = "http://127.0.0.1:" + server.getAddress().getPort();
            byte[] metadata = """
                    {"issuer":"%1$s","authorization_endpoint":"%1$s/authorize","token_endpoint":"%1$s/token",
                    "jwks_uri":"%1$s/jwks","subject_types_supported":["public"],
                    "response_types_supported":["code"],"id_token_signing_alg_values_supported":["RS256"]}
                    """.formatted(issuer).getBytes(StandardCharsets.UTF_8);
            server.createContext("/.well-known/openid-configuration", (exchange) -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, metadata.length);
                exchange.getResponseBody().write(metadata);
                exchange.close();
            });
            server.start();
            openIdMetadata = server;
            return issuer;
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private HttpResponse<String> send(String path, String authorization, String contentType, String body)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BASE + path))
            .timeout(Duration.ofSeconds(30))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .header("Content-Type", contentType);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String member(String json, String name) {
        Matcher matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        assertThat(matcher.find()).as(name + " in " + json).isTrue();
        return matcher.group(1);
    }

    private static String claimsOf(String set) {
        return new String(Base64.getUrlDecoder().decode(set.split("\\.")[1]), StandardCharsets.UTF_8);
    }

    /**
     * A SET of the identity provider for the stream the application has there.
     */
    @SuppressWarnings("unchecked")
    private static String sessionRevoked(Map<String, Object> subject) {
        List<String> audience = (List<String>) identityProvider.streams().get(0).get("aud");
        return identityProvider
            .signSet(identityProvider.setClaims("CaepSessionRevoked", subject).audience(audience).build());
    }

    private String pollPathOfANewStream() throws Exception {
        HttpResponse<String> created = send("/streams", "Bearer " + SERVICE_TOKEN, "application/json",
                "{\"delivery\":{\"method\":\"urn:ietf:rfc:8936\"},\"events_requested\":[\"" + SESSION_REVOKED + "\"]}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return URI.create(member(created.body(), "endpoint_url")).getPath();
    }

    @Test
    void eventOfTheIdentityProviderReachesTheServiceBehindTheApplication() throws Exception {
        // the application registered its stream at the identity provider when it started
        await().atMost(Duration.ofSeconds(10)).until(() -> !identityProvider.streams().isEmpty());
        String poll = pollPathOfANewStream();
        Map<String, Object> alice = SsfSubjectIdentifiers.issSub(identityProvider.issuer(), "alice");

        // a SET that does not come with what the identity provider was told to send is
        // refused, and nothing of it is passed on
        assertThat(send("/ssf/push", "Bearer wrong", "application/secevent+jwt", sessionRevoked(alice)).statusCode())
            .isEqualTo(401);
        assertThat(send(poll, "Bearer " + SERVICE_TOKEN, "application/json", "{}").body()).doesNotContain("eyJ");

        // the identity provider pushes a SET
        assertThat(
                send("/ssf/push", "Bearer example-relay-push-secret", "application/secevent+jwt", sessionRevoked(alice))
                    .statusCode())
            .isEqualTo(202);

        // the service fetches one of its own: from the application, about the same user
        HttpResponse<String> polled = send(poll, "Bearer " + SERVICE_TOKEN, "application/json", "{}");
        assertThat(polled.statusCode()).isEqualTo(200);
        Matcher set = Pattern.compile("\"(eyJ[^\"]+)\"").matcher(polled.body());
        assertThat(set.find()).as(polled.body()).isTrue();
        String claims = claimsOf(set.group(1));
        assertThat(member(claims, "iss")).isEqualTo(BASE);
        assertThat(claims).contains(SESSION_REVOKED).contains("\"sub\":\"alice\"").contains("event_timestamp");
        assertThat(set.find()).as("one SET").isFalse();
    }

    @Test
    void serviceWithoutItsTokenIsTurnedAway() throws Exception {
        assertThat(send("/streams", null, "application/json", "{}").statusCode()).isEqualTo(401);
        assertThat(send("/streams", "Bearer example-relay-push-secret", "application/json", "{}").statusCode())
            .isEqualTo(401);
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
