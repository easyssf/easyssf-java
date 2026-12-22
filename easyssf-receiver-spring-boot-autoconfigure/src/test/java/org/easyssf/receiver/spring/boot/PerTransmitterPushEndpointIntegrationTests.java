package org.easyssf.receiver.spring.boot;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.push.SsfPushHandler;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;

/**
 * A receiver with a push endpoint for each transmitter next to the shared one: two
 * transmitters push, each with a header of its own, a third one is polled.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = { "easyssf.receiver.jdbc.enabled=false", "easyssf.receiver.http.use-rest-client=false",
                "easyssf.receiver.push.endpoints=both",
                "easyssf.receiver.expected-audience=" + TestTransmitter.AUDIENCE,
                "easyssf.receiver.push.expected-auth-header=Bearer keycloak-secret",
                "easyssf.receiver.transmitters.partner.expected-audience=" + TestTransmitter.AUDIENCE,
                "easyssf.receiver.transmitters.partner.push.expected-auth-header=Bearer partner-secret",
                "easyssf.receiver.transmitters.polled.expected-audience=" + TestTransmitter.AUDIENCE,
                "easyssf.receiver.transmitters.polled.delivery-method=poll",
                "easyssf.receiver.transmitters.polled.transmitter-access-token=" + TestTransmitter.ACCESS_TOKEN,
                "easyssf.receiver.transmitters.polled.poll.auto-startup=false" })
class PerTransmitterPushEndpointIntegrationTests {

    private static final TestTransmitter keycloak = new TestTransmitter();

    private static final TestTransmitter partner = new TestTransmitter();

    private static final TestTransmitter polled = new TestTransmitter();

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private List<String> handledSets;

    @DynamicPropertySource
    static void transmitterProperties(DynamicPropertyRegistry registry) {
        registry.add("easyssf.receiver.transmitter-issuer", keycloak::issuer);
        registry.add("easyssf.receiver.transmitters.partner.transmitter-issuer", partner::issuer);
        registry.add("easyssf.receiver.transmitters.polled.transmitter-issuer", polled::issuer);
        registry.add("easyssf.receiver.transmitters.polled.poll.endpoint-url", polled::pollUri);
    }

    @AfterAll
    static void stopTransmitters() {
        keycloak.close();
        partner.close();
        polled.close();
    }

    @BeforeEach
    void forgetHandledSets() {
        this.handledSets.clear();
    }

    @Test
    void nameThatIsNotATransmitterThatPushesIsNotFound() throws Exception {
        assertThat(push("/ssf/push/nobody", "Bearer keycloak-secret", set(keycloak)).statusCode()).isEqualTo(404);
        // a transmitter of the receiver, but polled: it has no push endpoint
        assertThat(push("/ssf/push/polled", null, set(polled)).statusCode()).isEqualTo(404);
        assertThat(push("/ssf/push/partner/more", "Bearer partner-secret", set(partner)).statusCode())
            .isNotEqualTo(202);
        assertThat(this.handledSets).isEmpty();
    }

    @Test
    void endpointOfATransmitterRejectsTheSetOfAnotherTransmitter() throws Exception {
        // a valid SET of keycloak, with the header of keycloak and with the one of the
        // endpoint
        assertThat(push("/ssf/push/partner", "Bearer keycloak-secret", set(keycloak)).statusCode()).isEqualTo(401);
        HttpResponse<String> response = push("/ssf/push/partner", "Bearer partner-secret", set(keycloak));
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("invalid_issuer");
        assertThat(push("/ssf/push/default", "Bearer keycloak-secret", set(partner)).statusCode()).isEqualTo(400);
        assertThat(this.handledSets).isEmpty();
    }

    @Test
    void endpointOfATransmitterChecksItsHeaderBeforeItReadsTheBody() throws Exception {
        // more than a SET may have: answered with 413 once the body was read
        String tooLarge = "x".repeat(SsfPushHandler.MAX_SET_SIZE + 1);
        assertThat(push("/ssf/push/partner", null, tooLarge).statusCode()).isEqualTo(401);
        assertThat(push("/ssf/push/partner", "Bearer wrong", tooLarge).statusCode()).isEqualTo(401);
        assertThat(push("/ssf/push/partner", "Bearer partner-secret", tooLarge).statusCode()).isEqualTo(413);
        // the shared endpoint has to read the SET to know whose header to expect
        assertThat(push("/ssf/push", "Bearer wrong", tooLarge).statusCode()).isEqualTo(413);
    }

    @Test
    void endpointOfATransmitterAcceptsItsSets() throws Exception {
        assertThat(push("/ssf/push/default", "Bearer keycloak-secret", set(keycloak)).statusCode()).isEqualTo(202);
        assertThat(push("/ssf/push/partner", "Bearer partner-secret", set(partner)).statusCode()).isEqualTo(202);
        assertThat(this.handledSets).containsExactly(keycloak.issuer(), partner.issuer());
    }

    @Test
    void sharedEndpointServesAllTransmittersAsBefore() throws Exception {
        assertThat(push("/ssf/push", "Bearer keycloak-secret", set(keycloak)).statusCode()).isEqualTo(202);
        assertThat(push("/ssf/push", "Bearer partner-secret", set(partner)).statusCode()).isEqualTo(202);
        assertThat(push("/ssf/push", "Bearer partner-secret", set(keycloak)).statusCode()).isEqualTo(401);
        assertThat(this.handledSets).containsExactly(keycloak.issuer(), partner.issuer());
    }

    @Test
    void endpointOfATransmitterOnlyTakesPost() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/ssf/push/partner")).GET().build();
        HttpResponse<String> response = this.http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(405);
        assertThat(response.headers().firstValue("Allow")).hasValue("POST");
    }

    private HttpResponse<String> push(String path, String authorization, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
            .header("Content-Type", "application/secevent+jwt")
            .POST(HttpRequest.BodyPublishers.ofString(body));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + this.port + path);
    }

    private static String set(TestTransmitter transmitter) {
        return transmitter.signSet(transmitter.setClaims("CaepSessionRevoked", opaque("session-1"))
            .audience(TestTransmitter.AUDIENCE)
            .build());
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class PerTransmitterEndpointsApplication {

        @Bean
        List<String> handledSets() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        SsfEventHandler recordingHandler(List<String> handledSets) {
            return (eventContext) -> handledSets.add(eventContext.eventToken().iss());
        }

    }

}
