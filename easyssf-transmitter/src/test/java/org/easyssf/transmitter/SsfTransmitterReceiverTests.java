package org.easyssf.transmitter;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.receiver.event.SsfEventContext;
import org.easyssf.receiver.http.JdkSsfHttpClient;
import org.easyssf.receiver.http.SsfHttpClient;
import org.easyssf.receiver.poll.SsfPoller;
import org.easyssf.receiver.push.SsfPushHandler;
import org.easyssf.receiver.push.SsfPushResponse;
import org.easyssf.receiver.set.InMemorySsfJtiDedupStore;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.stream.SsfReceiverStream;
import org.easyssf.receiver.stream.SsfStreamClient;
import org.easyssf.receiver.stream.SsfStreamRegistrar;
import org.easyssf.receiver.stream.SsfStreamVerification;
import org.easyssf.receiver.transmitter.SsfTransmitterMetadataResolver;
import org.easyssf.test.TestTlsIdentity;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.delivery.push.JdkSsfSetPusher;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The receiver of {@code easyssf-receiver} against the transmitter, over https: it
 * registers its stream, has it verified and gets an event, polled and pushed.
 */
class SsfTransmitterReceiverTests {

    private static final String ACCESS_TOKEN = "receiver-token";

    private static final String PUSH_AUTHORIZATION = "Bearer push-secret";

    private static final SsfSubject USER = SsfSubject
        .from(SsfSubjectIdentifiers.issSub("https://idp.example", "user-1"));

    @TempDir
    Path directory;

    private TestTransmitterServer server;

    private HttpsServer pushEndpoint;

    private SsfTransmitter transmitter;

    private final InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore();

    private final List<SsfEventContext> handled = new CopyOnWriteArrayList<>();

    private final SsfReceiverStream receiverStream = new SsfReceiverStream();

    private final SsfStreamVerification streamVerification = new SsfStreamVerification();

    private SsfHttpClient http;

    private SsfStreamClient streamClient;

    private SsfSetProcessor processor;

    @BeforeEach
    void setUp() throws IOException {
        TestTlsIdentity tls = TestTlsIdentity.create(this.directory, "localhost");

        this.server = new TestTransmitterServer(tls.sslContext(), 0);
        SsfTransmitterSettings settings = SsfTransmitterSettings.builder(this.server.issuer("localhost"))
            .audience((receiver) -> List.of("https://receiver.example"))
            .build();
        this.transmitter = SsfTransmitter.builder(settings, NimbusSsfSetSigner.generate())
            .outboxStore(this.outbox)
            .pusher(new JdkSsfSetPusher(HttpClient.newBuilder()
                .sslContext(TestTlsIdentity.trusting(tls))
                .connectTimeout(Duration.ofSeconds(5))
                .build()))
            .build();
        this.server.serve(new SsfTransmitterEndpoints(this.transmitter,
                new FixedTokenSsfReceiverAuthenticator("receiver", ACCESS_TOKEN)));

        // the receiver
        this.http = new JdkSsfHttpClient(Duration.ofSeconds(5), Duration.ofSeconds(10), TestTlsIdentity.trusting(tls));
        SsfTransmitterMetadataResolver metadata = new SsfTransmitterMetadataResolver(this.transmitter.getIssuer(), null,
                this.http);
        this.streamClient = new SsfStreamClient(this.http, () -> ACCESS_TOKEN, metadata);
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(this.transmitter.getIssuer(),
                () -> metadata.resolve().jwksUri().toString(), this.http);
        verifier.setExpectedAudiences(this.receiverStream::getAudience);
        this.streamVerification.setStreamId(this.receiverStream::getStreamId);
        this.streamVerification.setRejectUnrequestedState(true);
        this.processor = new SsfSetProcessor(verifier, new InMemorySsfJtiDedupStore(100), List.of(this.handled::add));
        this.processor.setStreamVerification(this.streamVerification);

        SsfPushHandler pushHandler = new SsfPushHandler(this.processor, PUSH_AUTHORIZATION);
        this.pushEndpoint = HttpsServer.create(new InetSocketAddress(0), 0);
        this.pushEndpoint.setHttpsConfigurator(new HttpsConfigurator(tls.sslContext()));
        this.pushEndpoint.createContext("/ssf/push", (exchange) -> push(pushHandler, exchange));
        this.pushEndpoint.start();
    }

    private static void push(SsfPushHandler pushHandler, HttpExchange exchange) throws IOException {
        try (exchange) {
            SsfPushResponse response = pushHandler.handle(exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestBody().readAllBytes());
            if (response.body() == null) {
                exchange.sendResponseHeaders(response.status(), -1);
                return;
            }
            byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", SsfPushResponse.CONTENT_TYPE);
            exchange.sendResponseHeaders(response.status(), body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }

    @AfterEach
    void tearDown() {
        this.processor.close();
        this.transmitter.close();
        this.pushEndpoint.stop(0);
        this.server.close();
    }

    private URI pushEndpoint() {
        return URI.create("https://localhost:" + this.pushEndpoint.getAddress().getPort() + "/ssf/push");
    }

    private SsfStreamConfiguration register(SsfStreamRequest desired) {
        return SsfStreamRegistrar.forManagedStream(this.streamClient, this.receiverStream, desired).register();
    }

    /**
     * @return how many SETs wait in the outbox for the receiver
     */
    private long waiting(String kind, SsfStreamConfiguration stream) {
        return this.outbox.count(new SsfOutboxOwner(kind, this.transmitter.getIssuer(), stream.streamId()),
                SsfOutboxStatus.PENDING);
    }

    private List<String> handledEventTypes() {
        return this.handled.stream().flatMap((context) -> context.eventTypes().stream()).toList();
    }

    @Test
    void pushWithAnotherAuthorizationIsNotAcceptedByTheReceiver() {
        SsfStreamConfiguration stream = register(
                SsfStreamRequest.push(pushEndpoint(), "Bearer something-else", List.of("CaepSessionRevoked"), null));
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);

        await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(5)).until(() -> this.handled.isEmpty());
        // the SET is not lost: it waits for the receiver to accept it
        assertThat(waiting(SsfOutboxKinds.PUSH, stream)).isEqualTo(1);
    }

    @Test
    void receiverPollsItsEvents() {
        SsfStreamConfiguration stream = register(
                SsfStreamRequest.poll(List.of("CaepSessionRevoked", "CaepCredentialChange"), "polled"));
        assertThat(stream.issuer()).isEqualTo(this.transmitter.getIssuer());
        assertThat(stream.eventsDelivered()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED,
                SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        SsfPoller poller = new SsfPoller(this.http, () -> ACCESS_TOKEN,
                () -> this.receiverStream.getConfiguration()
                    .map(SsfStreamConfiguration::deliveryEndpointUrl)
                    .orElse(null),
                this.processor);
        assertThat(poller.pollNow()).isZero();

        this.streamVerification.requestVerification(this.streamClient, stream.streamId());
        assertThat(poller.pollNow()).isEqualTo(1);
        assertThat(this.streamVerification.isPending()).isFalse();

        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked",
                Map.of("initiating_entity", "admin", "reason_admin", Map.of("en", "test"))), USER);
        assertThat(poller.pollNow()).isEqualTo(1);
        assertThat(handledEventTypes()).containsExactly(SsfEventTypes.SSF_STREAM_VERIFICATION,
                SsfEventTypes.CAEP_SESSION_REVOKED);
        SsfEventContext event = this.handled.get(1);
        assertThat(event.subject().issuer()).isEqualTo("https://idp.example");
        assertThat(event.subject().subject()).isEqualTo("user-1");
        assertThat(SsfCaepEvent.in(event.eventToken()).get(0).initiatingEntity()).isEqualTo("admin");

        // acknowledged with the poll that follows at the latest
        poller.pollNow();
        assertThat(waiting(SsfOutboxKinds.POLL, stream)).isZero();
        assertThat(this.handled).hasSize(2);
    }

    @Test
    void receiverGetsItsEventsPushed() {
        SsfStreamConfiguration stream = register(
                SsfStreamRequest.push(pushEndpoint(), PUSH_AUTHORIZATION, List.of("CaepSessionRevoked"), "pushed"));
        assertThat(stream.deliveryEndpointUrl()).isEqualTo(pushEndpoint());

        this.streamVerification.requestVerification(this.streamClient, stream.streamId());
        await().atMost(Duration.ofSeconds(10)).until(() -> this.handled.size() == 1);
        assertThat(this.streamVerification.isPending()).isFalse();

        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        await().atMost(Duration.ofSeconds(10)).until(() -> this.handled.size() == 2);
        assertThat(handledEventTypes()).containsExactly(SsfEventTypes.SSF_STREAM_VERIFICATION,
                SsfEventTypes.CAEP_SESSION_REVOKED);
        await().atMost(Duration.ofSeconds(5)).until(() -> waiting(SsfOutboxKinds.PUSH, stream) == 0);
    }

    @Test
    void receiverUpdatesAndDeletesItsStream() {
        SsfStreamConfiguration stream = register(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), "first"));
        // the same receiver comes back with other wishes: the stream is updated, not
        // created anew
        SsfStreamConfiguration again = register(
                SsfStreamRequest.poll(List.of("CaepSessionRevoked", "RiscAccountDisabled"), "second"));
        assertThat(again.streamId()).isEqualTo(stream.streamId());
        assertThat(again.description()).isEqualTo("second");
        assertThat(again.eventsDelivered()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED,
                SsfEventTypes.RISC_ACCOUNT_DISABLED);
        assertThat(this.streamClient.getStatus(stream.streamId()).status()).isEqualTo("enabled");
        assertThat(this.streamClient.updateStatus(stream.streamId(), "paused", "maintenance").reason())
            .isEqualTo("maintenance");

        this.streamClient.deleteStream(stream.streamId());
        assertThat(this.streamClient.getStreams()).isEmpty();
    }

}
