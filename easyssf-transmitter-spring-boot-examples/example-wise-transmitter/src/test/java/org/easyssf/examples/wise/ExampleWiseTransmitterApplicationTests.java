package org.easyssf.examples.wise;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The walk through the README: a relying party finds the transmitter of the trust domain,
 * creates a stream, follows the trust domain, and fetches the events about its workloads.
 */
@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
class ExampleWiseTransmitterApplicationTests {

    private static final String WISE = "https://schemas.openid.net/secevent/wise/event-type/";

    private static final int PORT = freePort();

    private static final String BASE = "http://localhost:" + PORT;

    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("easyssf.transmitter.issuer", () -> BASE);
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

    /** the claims of the SETs of a poll response, as JSON text */
    private static List<String> sets(String pollResponse) {
        List<String> claims = new ArrayList<>();
        Matcher set = Pattern.compile("\"[^\"]+\"\\s*:\\s*\"([A-Za-z0-9_-]+)\\.([A-Za-z0-9_-]+)\\.[A-Za-z0-9_-]+\"")
            .matcher(pollResponse);
        while (set.find()) {
            claims.add(new String(Base64.getUrlDecoder().decode(set.group(2)), StandardCharsets.UTF_8));
        }
        return claims;
    }

    /**
     * A stream of the receiver that is new: it has one stream, and the one of another
     * test goes first.
     * @return the response to its creation
     */
    private String newStream(String request) throws Exception {
        HttpResponse<String> existing = send("GET", "/streams", "demo-token", null);
        Matcher stream = Pattern.compile("\"stream_id\"\\s*:\\s*\"([^\"]+)\"").matcher(existing.body());
        while (stream.find()) {
            assertThat(send("DELETE", "/streams?stream_id=" + stream.group(1), "demo-token", null).statusCode())
                .isEqualTo(204);
        }
        HttpResponse<String> created = send("POST", "/streams", "demo-token", request);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return created.body();
    }

    private void follow(String streamId, String uri) throws Exception {
        HttpResponse<String> added = send("POST", "/subjects/add", "demo-token",
                "{\"stream_id\":\"" + streamId + "\",\"subject\":{\"format\":\"uri\",\"uri\":\"" + uri + "\"}}");
        assertThat(added.statusCode()).as(added.body()).isEqualTo(200);
    }

    @Test
    void relyingPartyFollowsATrustDomainAndLearnsWhatHappensToItsWorkloads() throws Exception {
        HttpResponse<String> metadata = send("GET", "/.well-known/ssf-configuration", null, null);
        assertThat(metadata.statusCode()).isEqualTo(200);
        // a stream gets the events of the subjects its receiver adds, and of no others
        assertThat(member(metadata.body(), "default_subjects")).isEqualTo("NONE");
        assertThat(URI.create(member(metadata.body(), "add_subject_endpoint")).getPath()).isEqualTo("/subjects/add");

        String created = newStream("{\"delivery\":{\"method\":\"urn:ietf:rfc:8936\"},\"events_requested\":[\"" + WISE
                + "workload-disabled\",\"" + WISE + "credential-revoked\",\"" + WISE + "trust-anchor-rotated\"]}");
        String streamId = member(created, "stream_id");
        String poll = URI.create(member(created, "endpoint_url")).getPath();

        // nothing about a workload the relying party does not follow
        assertThat(send("POST", "/workloads/payment-service/disable", null, null).body()).contains("\"sets\":[]");

        // it follows the trust domain, by its Workload Identifier Origin, and with it
        // every workload of the trust domain
        follow(streamId, "wimse://trust.example.com");

        HttpResponse<String> disabled = send("POST", "/workloads/payment-service/disable?reason=compromise", null,
                null);
        assertThat(disabled.statusCode()).isEqualTo(200);
        String txn = member(disabled.body(), "txn");

        HttpResponse<String> polled = send("POST", poll, "demo-token", "{}");
        assertThat(polled.statusCode()).isEqualTo(200);
        List<String> sets = sets(polled.body());
        // the workload that was disabled and its credential that was revoked with it
        assertThat(sets).hasSize(2);
        assertThat(sets).anyMatch((claims) -> claims.contains(WISE + "workload-disabled"))
            .anyMatch((claims) -> claims.contains(WISE + "credential-revoked"));
        for (String claims : sets) {
            // one cause: the same txn (WISE, "Correlating Related Events")
            assertThat(member(claims, "txn")).isEqualTo(txn);
            // the subject is the workload, a top-level sub_id in the uri format
            assertThat(member(claims, "format")).isEqualTo("uri");
            assertThat(member(claims, "uri")).isEqualTo("wimse://trust.example.com/workload/payment-service");
            // every WISE event says when it happened, as a number
            assertThat(claims).containsPattern("\"event_timestamp\"\\s*:\\s*\\d{10}\\b");
        }
        assertThat(sets).anyMatch((claims) -> claims.contains("\"credential_type\":\"wit\"")
                && claims.contains("\"reason\":\"compromise\""));

        // an event the stream did not ask for is not delivered
        assertThat(send("POST", "/events/credential-compromised?workload=payment-service", null,
                "{\"credential_type\":\"wit\"}")
            .body()).contains("\"sets\":[]");

        // an event about the trust domain itself has the trust domain as its subject
        HttpResponse<String> rotated = send("POST", "/events/trust-anchor-rotated", null,
                "{\"anchor_type\":\"jwks\",\"trust_domain\":\"trust.example.com\"}");
        assertThat(rotated.body()).doesNotContain("\"sets\":[]");
        List<String> all = sets(send("POST", poll, "demo-token", "{}").body());
        assertThat(all).hasSize(3);
        assertThat(all).anyMatch((claims) -> claims.contains(WISE + "trust-anchor-rotated")
                && claims.contains("\"uri\":\"wimse://trust.example.com\"")
                && claims.contains("\"trust_domain\":\"trust.example.com\""));
    }

    /**
     * Every event type of the profile is one the transmitter supports, by the alias the
     * configuration registers for it, and one the application publishes.
     */
    @Test
    void everyEventTypeOfTheProfileIsDeliveredToAStreamThatFollowsItsSubject() throws Exception {
        // without events_requested a stream asks for every event type
        String created = newStream("{\"delivery\":{\"method\":\"urn:ietf:rfc:8936\"}}");
        String streamId = member(created, "stream_id");
        String poll = URI.create(member(created, "endpoint_url")).getPath();
        follow(streamId, "wimse://trust.example.com");
        // the partner of a federation is another trust domain
        follow(streamId, "wimse://partner.example.org");
        assertThat(WiseEventType.values()).hasSize(26);
        for (WiseEventType type : WiseEventType.values()) {
            assertThat(created).as(type.alias()).contains("\"" + WISE + type.eventName() + "\"");
            StringBuilder payload = new StringBuilder("{");
            for (String member : type.required()) {
                String value = member.equals("trust_domain") ? (type.eventName().startsWith("trust-domain-federation")
                        ? "partner.example.org" : "trust.example.com") : "x";
                payload.append((payload.length() > 1) ? "," : "")
                    .append('"')
                    .append(member)
                    .append("\":\"")
                    .append(value)
                    .append('"');
            }
            payload.append('}');
            String path = "/events/" + type.eventName()
                    + ((type.scope() == WiseEventType.Scope.WORKLOAD) ? "?workload=ledger" : "");
            HttpResponse<String> published = send("POST", path, null, payload.toString());
            assertThat(published.statusCode()).as(type.alias() + " " + published.body()).isEqualTo(200);
            assertThat(published.body()).as(type.alias())
                .contains("\"event\":\"" + type.alias() + "\"")
                .doesNotContain("\"sets\":[]");
        }
        List<String> sets = sets(send("POST", poll, "demo-token", "{}").body());
        assertThat(sets).hasSize(26);
        for (WiseEventType type : WiseEventType.values()) {
            String subject = switch (type.scope()) {
                case WORKLOAD -> "wimse://trust.example.com/workload/ledger";
                case TRUST_DOMAIN -> type.eventName().startsWith("trust-domain-federation")
                        ? "wimse://partner.example.org" : "wimse://trust.example.com";
            };
            assertThat(sets).as(type.alias())
                .anyMatch((claims) -> claims.contains("\"" + WISE + type.eventName() + "\"")
                        && claims.contains("\"uri\":\"" + subject + "\""));
        }
    }

    @Test
    void eventThatTheProfileDoesNotHaveOrThatLacksWhatItNeedsIsRefused() throws Exception {
        assertThat(send("POST", "/events/workload-teleported?workload=ledger", null, "{}").statusCode()).isEqualTo(404);
        // an event about a workload names the workload
        assertThat(send("POST", "/events/workload-enabled", null, "{}").statusCode()).isEqualTo(400);
        // and has the members the profile requires
        assertThat(send("POST", "/events/credential-issued?workload=ledger", null, "{}").statusCode()).isEqualTo(400);
        assertThat(send("POST", "/events/trust-anchor-added", null, "{\"anchor_type\":\"jwks\"}").statusCode())
            .isEqualTo(400);
        assertThat(send("POST", "/events/credential-issued?workload=ledger", null, "{\"credential_type\":\"wit\"}")
            .statusCode()).isEqualTo(200);
    }

    @Test
    void publicationAlwaysAddsANumericEventTimestamp() throws Exception {
        String created = newStream("{\"delivery\":{\"method\":\"urn:ietf:rfc:8936\"}}");
        follow(member(created, "stream_id"), "wimse://trust.example.com");
        String poll = URI.create(member(created, "endpoint_url")).getPath();
        for (String value : List.of("null", "\"yesterday\"")) {
            assertThat(send("POST", "/events/workload-enabled?workload=ledger", null,
                    "{\"event_timestamp\":" + value + "}")
                .statusCode()).isEqualTo(200);
        }
        List<String> claims = sets(send("POST", poll, "demo-token", "{}").body());
        assertThat(claims).hasSize(2)
            .allSatisfy((claim) -> assertThat(claim).containsPattern("\"event_timestamp\"\\s*:\\s*\\d{10}\\b"));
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
