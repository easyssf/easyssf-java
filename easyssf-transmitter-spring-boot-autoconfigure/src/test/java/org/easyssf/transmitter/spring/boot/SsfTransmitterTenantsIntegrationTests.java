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
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.registry.SsfTransmitters;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An application with a transmitter for each of its tenants, below a path of its own,
 * which share the stores of the application: what a receiver of one tenant must not reach
 * of another, and tenants that come and go while the application runs.
 */
@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SsfTransmitterTenantsIntegrationTests {

    private static final int PORT = freePort();

    private static final String BASE = "http://localhost:" + PORT;

    private static final String POLL_STREAM = "{\"delivery\":{\"method\":\"urn:ietf:rfc:8936\"}}";

    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired
    private SsfTransmitters transmitters;

    @Autowired
    private SsfStreamStore streamStore;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        // receivers of the configuration, which belong to no tenant
        registry.add("easyssf.transmitter.receivers.configured.access-token", () -> "configured-token");
    }

    @Test
    void tokenOfOneTenantIsRefusedAtAnother() throws Exception {
        HttpResponse<String> response = send("GET", "/tenants/globex/streams", "acme-token", null);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer error=\"invalid_token\"");
        assertThat(send("POST", "/tenants/globex/streams", "acme-token", POLL_STREAM).statusCode()).isEqualTo(401);
        // and a receiver of the configuration is one of no tenant
        assertThat(send("GET", "/tenants/acme/streams", "configured-token", null).statusCode()).isEqualTo(401);
    }

    @Test
    void streamOfOneTenantIsNotFoundAtAnother() throws Exception {
        String acmeStream = createStream("acme");
        String globexStream = createStream("globex");
        try {
            assertThat(
                    send("GET", "/tenants/globex/streams?stream_id=" + acmeStream, "globex-token", null).statusCode())
                .isEqualTo(404);
            assertThat(send("GET", "/tenants/globex/status?stream_id=" + acmeStream, "globex-token", null).statusCode())
                .isEqualTo(404);
            assertThat(send("POST", "/tenants/globex/poll/" + acmeStream, "globex-token", "{}").statusCode())
                .isEqualTo(404);
            assertThat(send("DELETE", "/tenants/globex/streams?stream_id=" + acmeStream, "globex-token", null)
                .statusCode()).isEqualTo(404);
            assertThat(send("GET", "/tenants/acme/streams?stream_id=" + acmeStream, "acme-token", null).statusCode())
                .isEqualTo(200);
        }
        finally {
            deleteStream("acme", acmeStream);
            deleteStream("globex", globexStream);
        }
    }

    @Test
    void eventOfOneTenantDoesNotReachTheStreamsOfAnother() throws Exception {
        String acmeStream = createStream("acme");
        String globexStream = createStream("globex");
        try {
            this.transmitters.resolve(BASE + "/tenants/acme")
                .orElseThrow()
                .publish(SsfCaepEvent.of("CaepSessionRevoked", Map.of("event_timestamp", 1798000000L)),
                        SsfSubject.from(SsfSubjectIdentifiers.email("user@acme.example")));

            assertThat(send("POST", "/tenants/globex/poll/" + globexStream, "globex-token", "{}").body())
                .contains("\"sets\":{}");
            String set = find(send("POST", "/tenants/acme/poll/" + acmeStream, "acme-token", "{}").body(),
                    "\"sets\":\\{\"[^\"]+\":\"([^\"]+)\"\\}");
            assertThat(claims(set)).contains("\"iss\":\"" + BASE + "/tenants/acme\"")
                .contains("\"aud\":\"acme-receiver\"");
            // signed with the key of the tenant, which is not the key of the other
            String kid = find(header(set), "\"kid\":\"([^\"]+)\"");
            assertThat(send("GET", "/tenants/acme/jwks", null, null).body()).contains(kid);
            assertThat(send("GET", "/tenants/globex/jwks", null, null).body()).doesNotContain(kid);
        }
        finally {
            deleteStream("acme", acmeStream);
            deleteStream("globex", globexStream);
        }
    }

    @Test
    void everyTenantPublishesItsOwnMetadata() throws Exception {
        for (String tenant : List.of("acme", "globex")) {
            HttpResponse<String> metadata = send("GET", "/.well-known/ssf-configuration/tenants/" + tenant, null, null);
            assertThat(metadata.statusCode()).isEqualTo(200);
            assertThat(metadata.body()).contains("\"issuer\":\"" + BASE + "/tenants/" + tenant + "\"")
                .contains("\"configuration_endpoint\":\"" + BASE + "/tenants/" + tenant + "/streams\"");
        }
        assertThat(send("GET", "/.well-known/ssf-configuration/tenants/initech", null, null).statusCode())
            .isEqualTo(404);
        assertThat(send("GET", "/.well-known/ssf-configuration", null, null).statusCode()).isEqualTo(404);
    }

    @Test
    @Order(Integer.MAX_VALUE)
    void tenantsComeAndGoWhileTheApplicationRuns() throws Exception {
        assertThat(send("GET", "/tenants/initech/streams", "initech-token", null).statusCode()).isEqualTo(404);

        SsfTransmitter initech = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(BASE + "/tenants/initech").build(), NimbusSsfSetSigner.generate())
            .streamStore(this.streamStore)
            .build();
        this.transmitters.register(initech);
        TenantsApplication.TOKENS.put(initech.getIssuer(),
                new FixedTokenSsfReceiverAuthenticator("initech-receiver", "initech-token"));
        String stream = createStream("initech");
        assertThat(send("GET", "/tenants/initech/streams?stream_id=" + stream, "acme-token", null).statusCode())
            .isEqualTo(401);

        // the tenant leaves: its endpoints are gone at once, and it takes its streams
        // along
        assertThat(initech.streamManagementService().deleteStreams()).isEqualTo(1);
        assertThat(this.streamStore.findAll(initech.getIssuer())).isEmpty();
        this.transmitters.unregister(initech.getIssuer()).orElseThrow().close();
        assertThat(send("GET", "/tenants/initech/streams?stream_id=" + stream, "initech-token", null).statusCode())
            .isEqualTo(404);
        assertThat(send("GET", "/tenants/initech/jwks", null, null).statusCode()).isEqualTo(404);
        assertThat(send("GET", "/tenants/acme/streams?stream_id=" + stream, "acme-token", null).statusCode())
            .isEqualTo(404);
    }

    private String createStream(String tenant) throws Exception {
        HttpResponse<String> created = send("POST", "/tenants/" + tenant + "/streams", tenant + "-token", POLL_STREAM);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return find(created.body(), "\"stream_id\":\"([^\"]+)\"");
    }

    private void deleteStream(String tenant, String streamId) throws Exception {
        assertThat(send("DELETE", "/tenants/" + tenant + "/streams?stream_id=" + streamId, tenant + "-token", null)
            .statusCode()).isEqualTo(204);
    }

    private HttpResponse<String> send(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BASE + path))
            .method(method,
                    (body != null) ? HttpRequest.BodyPublishers.ofString(body) : HttpRequest.BodyPublishers.noBody());
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String header(String jwt) {
        return new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[0]), StandardCharsets.UTF_8);
    }

    private static String claims(String jwt) {
        return new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8);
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

    @SpringBootConfiguration
    @EnableAutoConfiguration(
            excludeName = { "org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration",
                    "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
                    "org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration" })
    static class TenantsApplication {

        /**
         * The receivers of each tenant, by its issuer: what an application would keep
         * with its tenants.
         */
        static final Map<String, SsfReceiverAuthenticator> TOKENS = new ConcurrentHashMap<>();

        @Bean
        SsfTransmitter acme(SsfStreamStore streams, SsfStreamSubjectStore subjects, SsfOutboxStore outbox) {
            return tenant("acme", streams, subjects, outbox);
        }

        @Bean
        SsfTransmitter globex(SsfStreamStore streams, SsfStreamSubjectStore subjects, SsfOutboxStore outbox) {
            return tenant("globex", streams, subjects, outbox);
        }

        /**
         * Asks the receivers of the tenant that is called, and nobody else.
         */
        @Bean
        SsfReceiverAuthenticator tenantReceivers() {
            return (request) -> {
                SsfReceiverAuthenticator receivers = TOKENS.get(request.issuer());
                if (receivers != null) {
                    return receivers.authenticate(request);
                }
                return (request.authorization() != null) ? SsfReceiverAuthenticator.Result.rejected()
                        : SsfReceiverAuthenticator.Result.missing();
            };
        }

        private static SsfTransmitter tenant(String name, SsfStreamStore streams, SsfStreamSubjectStore subjects,
                SsfOutboxStore outbox) {
            SsfTransmitter transmitter = SsfTransmitter
                .builder(SsfTransmitterSettings.builder(BASE + "/tenants/" + name).build(),
                        NimbusSsfSetSigner.generate())
                .streamStore(streams)
                .subjectStore(subjects)
                .outboxStore(outbox)
                .build();
            TOKENS.put(transmitter.getIssuer(),
                    new FixedTokenSsfReceiverAuthenticator(name + "-receiver", name + "-token"));
            return transmitter;
        }

    }

}
