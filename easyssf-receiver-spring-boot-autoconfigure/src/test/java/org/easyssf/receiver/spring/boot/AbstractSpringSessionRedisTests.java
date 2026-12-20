package org.easyssf.receiver.spring.boot;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An application that logs users in with OpenID Connect and keeps their sessions with
 * Spring Session in Redis, in a Testcontainers container shared by the test classes.
 * Tagged {@code redis}: the normal build excludes these tests, {@code -Predis-tests} runs
 * them (Docker required).
 */
@Tag("redis")
@TestPropertySource(properties = {
        // Redis instead of the JDBC store of Spring Session, which the other tests of the
        // module
        // switch off both
        "spring.autoconfigure.exclude=org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration",
        "easyssf.receiver.jdbc.enabled=false",
        // a client registration, without which the OIDC client integration is not active
        "spring.security.oauth2.client.registration.idp.client-id=test-client",
        "spring.security.oauth2.client.registration.idp.client-secret=secret",
        "spring.security.oauth2.client.registration.idp.authorization-grant-type=authorization_code",
        "spring.security.oauth2.client.registration.idp.redirect-uri={baseUrl}/login/oauth2/code/{registrationId}",
        "spring.security.oauth2.client.registration.idp.scope=openid",
        "spring.security.oauth2.client.provider.idp.authorization-uri=http://127.0.0.1:1/auth",
        "spring.security.oauth2.client.provider.idp.token-uri=http://127.0.0.1:1/token",
        "spring.security.oauth2.client.provider.idp.jwk-set-uri=http://127.0.0.1:1/jwks",
        "spring.security.oauth2.client.provider.idp.user-name-attribute=sub" })
abstract class AbstractSpringSessionRedisTests {

    private static final String IMAGE = "redis:8.4.0-alpine3.22";

    /** started once, stopped with the JVM by Testcontainers */
    private static final GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse(IMAGE))
        .withExposedPorts(6379);

    static final TestTransmitter transmitter = new TestTransmitter();

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        if (!redis.isRunning()) {
            redis.start();
        }
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("easyssf.receiver.transmitter-issuer", transmitter::issuer);
        registry.add("easyssf.receiver.expected-audience", () -> TestTransmitter.AUDIENCE);
    }

    /**
     * Establishes a session for a user as if they had logged in at the identity provider
     * and returns its cookie.
     */
    String login(String subject, String sessionId, String issuer) throws Exception {
        String query = "sub=" + subject + "&sid=" + sessionId + "&iss="
                + URLEncoder.encode(issuer, StandardCharsets.UTF_8);
        HttpResponse<String> response = get("/test-login?" + query, null);
        assertThat(response.statusCode()).isEqualTo(200);
        String cookie = response.headers().firstValue("Set-Cookie").orElseThrow();
        return cookie.substring(0, cookie.indexOf(';'));
    }

    HttpResponse<String> push(String set) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/ssf/push"))
            .header("Content-Type", "application/secevent+jwt")
            .POST(HttpRequest.BodyPublishers.ofString(set))
            .build();
        return this.http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> get(String path, String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + this.port + path);
    }

}
