package org.easyssf.examples.multitenant;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The walk through the README: the tenants the application starts with, one that is added
 * and removed, and what a receiver of one of them gets and does not get.
 */
@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
class ExampleMultiTenantTransmitterApplicationTests {

    private static final int PORT = freePort();

    private static final String BASE = "http://localhost:" + PORT;

    private static final String POLL_STREAM = "{\"delivery\":{\"method\":\"urn:ietf:rfc:8936\"}}";

    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("example.base-url", () -> BASE);
    }

    @Test
    void receiverOfOneTenantIsNoReceiverOfAnother() throws Exception {
        assertThat(send("GET", "/tenants/globex/streams", "acme-token", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/tenants/acme/streams", null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/tenants/acme/streams", "acme-token", null).statusCode()).isEqualTo(200);
    }

    @Test
    void tenantThatDoesNotExistHasNoTransmitter() throws Exception {
        assertThat(send("GET", "/.well-known/ssf-configuration/tenants/nobody", null, null).statusCode())
            .isEqualTo(404);
        assertThat(send("GET", "/tenants/nobody/streams", "acme-token", null).statusCode()).isEqualTo(404);
        assertThat(send("POST", "/admin/tenants/nobody/users/alice/revoke-sessions", null, "").statusCode())
            .isEqualTo(404);
        assertThat(send("POST", "/admin/tenants/acme", null, "").statusCode()).isEqualTo(409);
        assertThat(send("POST", "/admin/tenants/Not%20A%20Name", null, "").statusCode()).isEqualTo(400);
    }

    @Test
    void eventOfATenantGoesToTheReceiversOfThatTenant() throws Exception {
        String acmeStream = createStream("acme", "acme-token");
        String globexStream = createStream("globex", "globex-token");

        HttpResponse<String> revoked = send("POST", "/admin/tenants/acme/users/alice/revoke-sessions", null, "");
        assertThat(revoked.statusCode()).isEqualTo(200);
        // one SET, for the one stream of acme
        String jti = find(revoked.body(), "\"sets\":\\[\"([^\"]+)\"\\]");

        assertThat(send("POST", "/tenants/globex/poll/" + globexStream, "globex-token", "{}").body())
            .contains("\"sets\":{}");
        String set = find(send("POST", "/tenants/acme/poll/" + acmeStream, "acme-token", "{}").body(),
                "\"sets\":\\{\"" + jti + "\":\"([^\"]+)\"\\}");
        assertThat(new String(Base64.getUrlDecoder().decode(set.split("\\.")[1]), StandardCharsets.UTF_8))
            .contains("\"iss\":\"" + BASE + "/tenants/acme\"")
            .contains("\"aud\":\"" + BASE + "/tenants/acme/receivers/receiver\"")
            .contains("\"sub\":\"alice\"")
            .contains("caep/event-type/session-revoked");
    }

    @Test
    void tenantIsServedFromTheMomentItIsAddedUntilItIsRemoved() throws Exception {
        HttpResponse<String> added = send("POST", "/admin/tenants/initech", null, "");
        assertThat(added.statusCode()).isEqualTo(201);
        assertThat(added.body()).contains("\"issuer\":\"" + BASE + "/tenants/initech\"")
            .contains("\"ssf_configuration\":\"" + BASE + "/.well-known/ssf-configuration/tenants/initech\"");
        String token = find(added.body(), "\"receiver_token\":\"([^\"]+)\"");
        // the list does not show tokens
        assertThat(send("GET", "/admin/tenants", null, null).body()).contains("initech").doesNotContain(token);

        assertThat(send("GET", "/.well-known/ssf-configuration/tenants/initech", null, null).statusCode())
            .isEqualTo(200);
        String stream = createStream("initech", token);
        assertThat(send("GET", "/tenants/acme/streams?stream_id=" + stream, "acme-token", null).statusCode())
            .isEqualTo(404);

        assertThat(send("DELETE", "/admin/tenants/initech", null, null).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/.well-known/ssf-configuration/tenants/initech", null, null).statusCode())
            .isEqualTo(404);
        assertThat(send("GET", "/tenants/initech/streams", token, null).statusCode()).isEqualTo(404);
        assertThat(send("DELETE", "/admin/tenants/initech", null, null).statusCode()).isEqualTo(404);

        // a tenant of that name again is a new one: no stream of the old one is left for
        // it
        HttpResponse<String> again = send("POST", "/admin/tenants/initech", null, "");
        String newToken = find(again.body(), "\"receiver_token\":\"([^\"]+)\"");
        assertThat(send("GET", "/tenants/initech/streams", token, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/tenants/initech/streams", newToken, null).body()).isEqualTo("[]");
        assertThat(send("DELETE", "/admin/tenants/initech", null, null).statusCode()).isEqualTo(204);
    }

    private String createStream(String tenant, String token) throws Exception {
        HttpResponse<String> created = send("POST", "/tenants/" + tenant + "/streams", token, POLL_STREAM);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return find(created.body(), "\"stream_id\":\"([^\"]+)\"");
    }

    private HttpResponse<String> send(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BASE + path))
            .method(method,
                    (body != null) ? HttpRequest.BodyPublishers.ofString(body) : HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null && !body.isEmpty()) {
            request.header("Content-Type", "application/json");
        }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String find(String text, String pattern) {
        Matcher matcher = Pattern.compile(pattern).matcher(text);
        assertThat(matcher.find()).as(pattern + " in " + text).isTrue();
        return matcher.group(1);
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
