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
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.transmitter.SsfTransmitter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.handler.MappedInterceptor;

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

    private HttpResponse<String> crossOrigin(String method, String path, String requestMethod) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + PORT + path))
            .method(method, HttpRequest.BodyPublishers.noBody())
            .header("Origin", "https://console.example");
        if (requestMethod != null) {
            request.header("Access-Control-Request-Method", requestMethod)
                .header("Access-Control-Request-Headers", "x-requested-with");
        }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void permitsNoOtherOriginWhereAReceiverAuthenticates() throws Exception {
        for (String path : List.of("/tenants/acme/streams", "/tenants/acme/status", "/tenants/acme/verify",
                "/tenants/acme/poll/any")) {
            for (String method : List.of("GET", "POST")) {
                HttpResponse<String> preflight = crossOrigin("OPTIONS", path, method);
                // Spring MVC answers a preflight request itself, with 200 and nothing
                // that permits it: what a browser goes by is the header
                assertThat(preflight.headers().firstValue("Access-Control-Allow-Origin")).as(path).isEmpty();
            }
            HttpResponse<String> read = crossOrigin("GET", path, null);
            assertThat(read.headers().firstValue("Access-Control-Allow-Origin")).as(path).isEmpty();
        }
    }

    @Test
    void letsAPageOfAnotherOriginReadMetadataAndKeys() throws Exception {
        for (String path : List.of("/.well-known/ssf-configuration/tenants/acme", "/tenants/acme/jwks")) {
            HttpResponse<String> preflight = crossOrigin("OPTIONS", path, "GET");
            assertThat(preflight.statusCode()).as(path).isIn(200, 204);
            assertThat(preflight.headers().allValues("Access-Control-Allow-Origin")).as(path).containsExactly("*");
            assertThat(preflight.headers().firstValue("Access-Control-Allow-Methods")).as(path).hasValue("GET");
            assertThat(preflight.headers().firstValue("Access-Control-Allow-Headers")).as(path)
                .hasValue("x-requested-with");
            assertThat(preflight.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();
            for (HttpResponse<String> read : List.of(crossOrigin("GET", path, null), send("GET", path, null, null))) {
                assertThat(read.statusCode()).as(path).isEqualTo(200);
                assertThat(read.headers().allValues("Access-Control-Allow-Origin")).as(path).containsExactly("*");
            }
        }
    }

    @Test
    void theApplicationAndTheTransmitterShareTheStateOfAnInterceptor() throws Exception {
        HttpResponse<String> application = send("GET", "/status", basic("user", "password"), null);
        HttpResponse<String> transmitter = send("GET", "/tenants/acme/jwks", null, null);
        String id = "X-Interceptor-Registration";
        assertThat(application.headers().allValues(id)).hasSize(1);
        assertThat(application.headers().allValues("X-Tenant-Interceptor")).isEmpty();
        assertThat(transmitter.headers().allValues("X-Tenant-Interceptor")).containsExactly("seen");
        assertThat(transmitter.headers().allValues(id)).isEqualTo(application.headers().allValues(id));
    }

    @Test
    void interceptorsOfTheApplicationSeeTheRequestsOfTheTransmitter() throws Exception {
        for (HttpResponse<String> response : List.of(send("GET", "/status", basic("user", "password"), null),
                send("GET", "/tenants/acme/jwks", null, null),
                send("GET", "/.well-known/ssf-configuration/tenants/acme", null, null),
                send("GET", "/tenants/acme/streams", "Bearer " + TOKEN, null),
                send("GET", "/tenants/acme/streams", null, null))) {
            assertThat(response.headers().allValues("X-Seen-By")).as(response.uri().getPath())
                .containsExactly("the interceptor of the application");
        }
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
    static class TestApplication implements WebMvcConfigurer {

        private int registrations;

        @Bean
        MappedInterceptor tenantInterceptor() {
            return new MappedInterceptor(new String[] { "/tenants/**" }, new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                    response.addHeader("X-Tenant-Interceptor", "seen");
                    return true;
                }
            });
        }

        // Even a global MVC mapping with credentials must leave transmitter endpoints
        // alone.
        @Override
        public void addCorsMappings(CorsRegistry registry) {
            registry.addMapping("/**")
                .allowedOrigins("https://console.example")
                .allowedMethods("GET", "POST")
                .allowCredentials(true);
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            String registration = Integer.toString(++this.registrations);
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                    response.addHeader("X-Interceptor-Registration", registration);
                    response.setHeader("X-Seen-By", "the interceptor of the application");
                    return true;
                }
            });
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                    response.setHeader("X-Seen-By", "an interceptor for other paths");
                    return true;
                }
            }).addPathPatterns("/other/**");
        }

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
