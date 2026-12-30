package org.easyssf.receiver.spring.boot.http;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.receiver.poll.SsfPoller;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.stream.SsfReceiverStream;
import org.easyssf.receiver.stream.SsfStreamClient;
import org.easyssf.receiver.stream.SsfStreamRegistrar;
import org.easyssf.receiver.transmitter.SsfTransmitterMetadataResolver;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class RestClientSsfHttpClientTests {

    private static final TestTransmitter transmitter = new TestTransmitter();

    private final SsfHttpClient httpClient = new RestClientSsfHttpClient(
            RestClient.builder().defaultHeader("User-Agent", "my-receiver/1.0").build());

    @BeforeEach
    void resetTransmitter() {
        transmitter.reset();
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
    }

    @Test
    void failedRequestWithUrlInTransportCauseDoesNotExposeIt() {
        RestClient rest = RestClient.builder().requestInterceptor((request, body, execution) -> {
            throw new IOException("Timeout calling " + request.getURI());
        }).build();
        URI url = URI.create("https://idp.example/poll?token=transport-secret");
        assertThatIOException().isThrownBy(() -> new RestClientSsfHttpClient(rest).execute(SsfHttpRequest.get(url)))
            .satisfies((ex) -> {
                for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
                    assertThat(cause.getMessage()).doesNotContain("transport-secret");
                }
            });
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void registrationKeepsEndpointQueriesOutOfLogs(CapturedOutput output) {
        URI metadata = URI.create("https://idp.example/metadata?token=metadata-secret");
        String discovery = """
                {"issuer":"https://idp.example","jwks_uri":"https://idp.example/jwks",
                 "configuration_endpoint":"https://idp.example/streams"}
                """;
        String stream = """
                {"stream_id":"test","iss":"https://idp.example","delivery":{"method":"urn:ietf:rfc:8936",
                 "endpoint_url":"https://idp.example/poll?token=poll-secret"}}
                """;
        SsfHttpClient client = (request) -> new SsfHttpResponse(200, Map.of(),
                request.uri().equals(metadata) ? discovery : stream);
        SsfStreamClient streams = new SsfStreamClient(client, () -> "token",
                new SsfTransmitterMetadataResolver("https://idp.example", metadata, client));
        SsfStreamConfiguration result = SsfStreamRegistrar.forExistingStream(streams, new SsfReceiverStream(), "test")
            .register();
        assertThat(result.deliveryEndpointUrl().getQuery()).isEqualTo("token=poll-secret");
        assertThat(output).doesNotContain("metadata-secret", "poll-secret");
    }

    @Test
    void failedTransportKeepsPollSecretsOutOfHealth() {
        RestClient rest = RestClient.builder().requestInterceptor((request, body, execution) -> {
            throw new IOException("test timeout");
        }).build();
        SsfSetProcessor processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of());
        URI url = URI.create("https://idp.example/poll?token=example-secret");
        SsfPoller poller = new SsfPoller(new RestClientSsfHttpClient(rest), () -> "token", () -> url, processor);
        assertThatIllegalStateException().isThrownBy(poller::pollNow);
        // no URL of the transmitter at all, and what went wrong by its type
        assertThat(poller.getLastPollError()).isEqualTo("Poll request failed: The request failed: java.io.IOException")
            .doesNotContain("idp.example", "example-secret");
    }

    /**
     * Spring names the URL it called in its exception. Something that logs the failure
     * with its causes prints every one of them.
     */
    @Test
    void failedTransportHasNoCauseThatNamesTheQuery() {
        RestClient rest = RestClient.builder().requestInterceptor((request, body, execution) -> {
            throw new IOException("test timeout");
        }).build();
        URI url = URI.create("https://user:example-password@idp.example/poll?token=example-secret");
        assertThatExceptionOfType(IOException.class)
            .isThrownBy(() -> new RestClientSsfHttpClient(rest).execute(SsfHttpRequest.get(url)))
            .satisfies((ex) -> {
                for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
                    assertThat(String.valueOf(cause.getMessage())).doesNotContain("example-password", "example-secret");
                }
                assertThat(ex.getMessage()).isEqualTo("The request failed: java.io.IOException");
                assertThat(ex.getCause()).isNull();
            });
    }

    @Test
    void returnsResponseWhateverItsStatus() throws Exception {
        SsfHttpResponse found = this.httpClient.execute(SsfHttpRequest.get(URI.create(transmitter.jwksUri())));
        assertThat(found.status()).isEqualTo(200);
        assertThat(found.header("content-type")).isEqualTo("application/json");
        assertThat(found.body()).contains("\"keys\"");

        SsfHttpResponse unauthorized = this.httpClient
            .execute(SsfHttpRequest.get(URI.create(transmitter.issuer() + "/streams")));
        assertThat(unauthorized.status()).isEqualTo(401);
        assertThat(unauthorized.isSuccessful()).isFalse();
    }

    @Test
    void cutsOffResponseLargerThanTheMaximum() throws Exception {
        RestClientSsfHttpClient bounded = new RestClientSsfHttpClient(RestClient.create());
        URI jwksUri = URI.create(transmitter.jwksUri());
        int size = bounded.execute(SsfHttpRequest.get(jwksUri)).body().getBytes(StandardCharsets.UTF_8).length;
        bounded.setMaxResponseSize(size - 1);
        assertThatIOException().isThrownBy(() -> bounded.execute(SsfHttpRequest.get(jwksUri)))
            .withMessageContaining("larger than the " + (size - 1) + " bytes accepted");
        bounded.setMaxResponseSize(size);
        assertThat(bounded.execute(SsfHttpRequest.get(jwksUri)).status()).isEqualTo(200);
    }

    @Test
    void reportsFailedConnectionAsIOException() {
        assertThatIOException().isThrownBy(
                () -> this.httpClient.execute(SsfHttpRequest.get(URI.create("http://127.0.0.1:1/unreachable"))));
    }

    @Test
    void sendsUserAgentOfTheRestClientUnlessTheRequestHasOne() throws IOException {
        this.httpClient.execute(SsfHttpRequest.get(URI.create(transmitter.jwksUri())));
        assertThat(transmitter.lastUserAgent()).isEqualTo("my-receiver/1.0");
        this.httpClient
            .execute(SsfHttpRequest.get(URI.create(transmitter.jwksUri())).withHeader("User-Agent", "special/2.0"));
        assertThat(transmitter.lastUserAgent()).isEqualTo("special/2.0");
    }

    @Test
    void sendsRequestsOfTheStreamClientIncludingPatch() {
        SsfStreamClient streamClient = new SsfStreamClient(this.httpClient, () -> TestTransmitter.ACCESS_TOKEN,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, this.httpClient));
        SsfStreamConfiguration created = streamClient
            .createStream(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), "rest client"));
        assertThat(created.description()).isEqualTo("rest client");
        SsfStreamConfiguration updated = streamClient.updateStream(created.streamId(),
                SsfStreamRequest.builder().description("updated").build());
        assertThat(updated.description()).isEqualTo("updated");
        streamClient.deleteStream(created.streamId());
        assertThat(streamClient.getStreams()).isEmpty();
    }

}
