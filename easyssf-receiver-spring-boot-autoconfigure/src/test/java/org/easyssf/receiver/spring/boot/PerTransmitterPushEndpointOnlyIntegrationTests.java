package org.easyssf.receiver.spring.boot;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.easyssf.receiver.event.SsfEventHandler;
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
 * A receiver that only has the push endpoints of its transmitters, at a path of its own:
 * the shared endpoint is switched off.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = { "easyssf.receiver.jdbc.enabled=false", "easyssf.receiver.http.use-rest-client=false",
                "easyssf.receiver.push.endpoints=per-transmitter", "easyssf.receiver.push.endpoint-path=/signals/",
                "easyssf.receiver.expected-audience=" + TestTransmitter.AUDIENCE })
class PerTransmitterPushEndpointOnlyIntegrationTests {

    private static final TestTransmitter transmitter = new TestTransmitter();

    // with timeouts: a request that gets no answer fails the test, it does not hold the
    // build for ever
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private List<String> handledSets;

    @DynamicPropertySource
    static void transmitterProperties(DynamicPropertyRegistry registry) {
        registry.add("easyssf.receiver.transmitter-issuer", transmitter::issuer);
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
    }

    @BeforeEach
    void forgetHandledSets() {
        this.handledSets.clear();
    }

    @Test
    void sharedEndpointDoesNotExist() throws Exception {
        for (String path : List.of("/signals", "/signals/", "/ssf/push")) {
            assertThat(push(path).statusCode()).as(path).isIn(401, 403, 404);
        }
        assertThat(this.handledSets).isEmpty();
    }

    @Test
    void transmitterPushesToTheEndpointWithItsName() throws Exception {
        assertThat(push("/signals/default").statusCode()).isEqualTo(202);
        assertThat(this.handledSets).containsExactly(transmitter.issuer());
    }

    private HttpResponse<String> push(String path) throws Exception {
        String set = transmitter.signSet(transmitter.setClaims("CaepSessionRevoked", opaque("session-1"))
            .audience(TestTransmitter.AUDIENCE)
            .build());
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.port + path))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/secevent+jwt")
            .POST(HttpRequest.BodyPublishers.ofString(set))
            .build();
        return this.http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class PerTransmitterEndpointsOnlyApplication {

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
