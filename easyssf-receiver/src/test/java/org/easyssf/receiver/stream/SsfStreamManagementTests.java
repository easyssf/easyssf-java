package org.easyssf.receiver.stream;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.receiver.http.ScriptedSsfHttpClient;
import org.easyssf.receiver.transmitter.ClientCredentialsSsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.SsfTransmitterMetadataResolver;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

class SsfStreamManagementTests {

    private static final URI PUSH_ENDPOINT = URI.create("https://receiver.example/ssf/push");

    private static final TestTransmitter transmitter = new TestTransmitter();

    /**
     * the registrations of these tests outlive their stop() on purpose, no need to wait
     * long
     */
    private static final Duration STOP_TIMEOUT = Duration.ofMillis(200);

    private static final SsfHttpClient http = new JdkSsfHttpClient();

    private final SsfReceiverStream receiverStream = new SsfReceiverStream();

    private ClientCredentialsSsfTransmitterTokenProvider tokenProvider;

    private SsfStreamClient streamClient;

    @BeforeEach
    void setUp() {
        transmitter.reset();
        this.tokenProvider = new ClientCredentialsSsfTransmitterTokenProvider(http, URI.create(transmitter.tokenUri()),
                TestTransmitter.CLIENT_ID, TestTransmitter.CLIENT_SECRET);
        this.streamClient = streamClient(this.tokenProvider.getAccessToken());
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
    }

    private static SsfStreamClient streamClient(String accessToken) {
        return new SsfStreamClient(http, () -> accessToken,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
    }

    @Test
    void quotedPushCredentialsAreRemovedBeforeTheMessageIsShortened() {
        String header = "Bearer push-secret-1234567890123456789012345";
        String message = "https://idp.example/streams?a=1 " + "x".repeat(215) + " " + header;
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient().respond(400, """
                {"description":"%s"}
                """.formatted(message));
        SsfStreamClient client = new SsfStreamClient(scripted, () -> "token",
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        SsfStreamRequest stream = SsfStreamRequest.push(PUSH_ENDPOINT, header, List.of("CaepSessionRevoked"), null);
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(() -> client.createStream(stream))
            .withMessageNotContaining("push-secret");
    }

    @Test
    void tokenProviderCachesAccessToken() {
        int requests = transmitter.tokenRequests();
        assertThat(this.tokenProvider.getAccessToken()).isEqualTo(TestTransmitter.ACCESS_TOKEN);
        assertThat(this.tokenProvider.getAccessToken()).isEqualTo(TestTransmitter.ACCESS_TOKEN);
        assertThat(transmitter.tokenRequests()).isEqualTo(requests);
    }

    @Test
    void tokenProviderAuthenticatesWithRequestBody() {
        ClientCredentialsSsfTransmitterTokenProvider provider = new ClientCredentialsSsfTransmitterTokenProvider(http,
                URI.create(transmitter.tokenUri()), TestTransmitter.CLIENT_ID, TestTransmitter.CLIENT_SECRET);
        provider.setAuthenticateWithRequestBody(true);
        provider.setScopes(List.of("ssf.read", "ssf.manage"));
        assertThat(provider.getAccessToken()).isEqualTo(TestTransmitter.ACCESS_TOKEN);
    }

    @Test
    void tokenProviderReportsRejectedCredentials() {
        ClientCredentialsSsfTransmitterTokenProvider provider = new ClientCredentialsSsfTransmitterTokenProvider(http,
                URI.create(transmitter.tokenUri()), TestTransmitter.CLIENT_ID, "wrong");
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(provider::getAccessToken);
    }

    @Test
    void managesStream() {
        assertThat(this.streamClient.getStreams()).isEmpty();

        SsfStreamConfiguration created = this.streamClient
            .createStream(SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer secret", List.of("CaepSessionRevoked"), "test"));
        assertThat(created.streamId()).isNotBlank();
        assertThat(created.issuer()).isEqualTo(transmitter.issuer());
        assertThat(created.audience()).containsExactly(TestTransmitter.CLIENT_ID + "/" + created.streamId());
        assertThat(created.deliveryMethod()).isEqualTo(SsfDeliveryMethod.PUSH.uri());
        assertThat(created.deliveryEndpointUrl()).isEqualTo(PUSH_ENDPOINT);
        assertThat(created.eventsRequested()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(created.description()).isEqualTo("test");

        assertThat(this.streamClient.getStreams()).extracting(SsfStreamConfiguration::streamId)
            .containsExactly(created.streamId());
        assertThat(this.streamClient.getStream(created.streamId()).deliveryEndpointUrl()).isEqualTo(PUSH_ENDPOINT);

        SsfStreamConfiguration updated = this.streamClient.updateStream(created.streamId(),
                SsfStreamRequest.builder().eventsRequested(SsfEventTypes.CAEP_CREDENTIAL_CHANGE).build());
        assertThat(updated.eventsRequested()).containsExactly(SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        assertThat(updated.deliveryEndpointUrl()).isEqualTo(PUSH_ENDPOINT);

        assertThat(this.streamClient.getStatus(created.streamId()).status()).isEqualTo(SsfStreamStatus.ENABLED);
        assertThat(this.streamClient.updateStatus(created.streamId(), SsfStreamStatus.PAUSED, "maintenance").status())
            .isEqualTo(SsfStreamStatus.PAUSED);

        this.streamClient.requestVerification(created.streamId(), "state-1");
        assertThat(transmitter.verificationRequests()).containsExactly("state-1");

        Map<String, Object> subject = Map.of("format", "email", "email", "alice@example.com");
        this.streamClient.addSubject(created.streamId(), subject, true);
        this.streamClient.removeSubject(created.streamId(), subject);
        assertThat(transmitter.addedSubjects()).containsExactly(subject);
        assertThat(transmitter.removedSubjects()).containsExactly(subject);

        this.streamClient.deleteStream(created.streamId());
        assertThat(this.streamClient.getStreams()).isEmpty();
    }

    /**
     * What code written for 0.9.0 calls, where a receiver asked for a stream with a
     * {@code SsfStreamConfiguration} and changed it with a map.
     */
    @Test
    @SuppressWarnings("removal")
    void managesStreamWithTheMethodsOfEarlierReleases() {
        SsfStreamConfiguration desired = SsfStreamConfiguration.push(PUSH_ENDPOINT, "Bearer secret",
                List.of("CaepSessionRevoked"), "test");
        assertThat(desired.request())
            .isEqualTo(SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer secret", List.of("CaepSessionRevoked"), "test"));
        assertThat(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null).deliveryMethod())
            .isEqualTo(SsfDeliveryMethod.POLL.uri());
        assertThat(new SsfStreamConfiguration(desired.claims())).isEqualTo(desired);

        SsfStreamConfiguration created = this.streamClient.createStream(desired);
        assertThat(created.deliveryEndpointUrl()).isEqualTo(PUSH_ENDPOINT);
        assertThat(created.description()).isEqualTo("test");
        // a record as it was, for code that was compiled against 0.9.0
        assertThat(SsfStreamConfiguration.class.isRecord()).isTrue();

        SsfStreamConfiguration updated = this.streamClient.updateStream(created.streamId(),
                Map.of("description", "changed"));
        assertThat(updated.description()).isEqualTo("changed");
        assertThat(updated.deliveryEndpointUrl()).isEqualTo(PUSH_ENDPOINT);

        SsfStreamConfiguration replaced = this.streamClient.replaceStream(created.streamId(),
                SsfStreamConfiguration.poll(List.of("CaepCredentialChange"), null));
        assertThat(replaced.deliveryMethod()).isEqualTo(SsfDeliveryMethod.POLL.uri());
        assertThat(replaced.eventsRequested()).containsExactly(SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        this.streamClient.deleteStream(created.streamId());

        // a member this library does not know is sent as it is, as it was until 0.9.0
        Map<String, Object> withVendorMember = new LinkedHashMap<>(desired.claims());
        withVendorMember.put("https://vendor.example/priority", "high");
        SsfStreamConfiguration vendor = this.streamClient.createStream(new SsfStreamConfiguration(withVendorMember));
        assertThat(transmitter.streams().getLast()).containsEntry("https://vendor.example/priority", "high");
        withVendorMember.put("https://vendor.example/priority", "low");
        this.streamClient.replaceStream(vendor.streamId(), new SsfStreamConfiguration(withVendorMember));
        assertThat(transmitter.streams().getLast()).containsEntry("https://vendor.example/priority", "low");
        this.streamClient.deleteStream(vendor.streamId());

        // what takes the place of that: a request with the member, and with one of its
        // delivery
        SsfStreamConfiguration extended = this.streamClient.createStream(SsfStreamRequest.builder()
            .delivery(SsfStreamDelivery.poll().withProperty("https://vendor.example/batch", 10))
            .eventsRequested("CaepSessionRevoked")
            .property("https://vendor.example/priority", "high")
            .build());
        assertThat(transmitter.streams().getLast()).containsEntry("https://vendor.example/priority", "high");
        assertThat(String.valueOf(transmitter.streams().getLast().get("delivery")))
            .contains("https://vendor.example/batch");
        this.streamClient.updateStream(extended.streamId(),
                SsfStreamRequest.builder().property("https://vendor.example/priority", "low").build());
        assertThat(transmitter.streams().getLast()).containsEntry("https://vendor.example/priority", "low");
        this.streamClient.deleteStream(extended.streamId());

        // and so is the stream a registrar creates
        Map<String, Object> pollWithVendorMember = new LinkedHashMap<>(
                SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null).claims());
        pollWithVendorMember.put("https://vendor.example/priority", "high");
        SsfStreamConfiguration registered = SsfStreamRegistrar
            .forManagedStream(this.streamClient, this.receiverStream, new SsfStreamConfiguration(pollWithVendorMember))
            .register();
        assertThat(this.receiverStream.getStreamId()).isEqualTo(registered.streamId());
        assertThat(transmitter.streams().getLast()).containsEntry("https://vendor.example/priority", "high");

        // and the delivery it updates an existing stream with: other events, and a
        // member of the delivery this library does not know
        Map<String, Object> delivery = new LinkedHashMap<>(SsfStreamDelivery.poll().claims());
        delivery.put("https://vendor.example/batch", 10);
        pollWithVendorMember.put("delivery", delivery);
        pollWithVendorMember.put("events_requested", List.of(SsfEventTypes.CAEP_CREDENTIAL_CHANGE));
        SsfStreamConfiguration again = SsfStreamRegistrar
            .forManagedStream(this.streamClient, new SsfReceiverStream(),
                    new SsfStreamConfiguration(pollWithVendorMember))
            .register();
        assertThat(again.streamId()).isEqualTo(registered.streamId());
        assertThat(again.eventsRequested()).containsExactly(SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        assertThat(String.valueOf(transmitter.streams().getLast().get("delivery")))
            .contains("https://vendor.example/batch");
    }

    @Test
    void reportsStatusOfFailedCalls() {
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(() -> streamClient("wrong-token").getStreams())
            .satisfies((ex) -> assertThat(ex.getStatusCode()).isEqualTo(401));
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(() -> this.streamClient.getStream("unknown"))
            .satisfies((ex) -> assertThat(ex.getStatusCode()).isEqualTo(404));
        assertThatExceptionOfType(SsfStreamException.class)
            .isThrownBy(() -> this.streamClient.updateStatus("unknown", SsfStreamStatus.PAUSED, null))
            .satisfies((ex) -> assertThat(ex.getStatusCode()).isEqualTo(404));
    }

    @Test
    void failedCallDoesNotReportTheBodyOfTheTransmitterAsItIs() {
        // a transmitter that echoes the rejected stream configuration: the message of the
        // exception is logged and shown by the health check
        String echo = "{\"err\":\"invalid_delivery\",\"description\":\"cannot push with 'Bearer top-secret'\","
                + "\"request\":{\"delivery\":{\"authorization_header\":\"Bearer top-secret\"}}}";
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient().respond(400, echo)
            .respond(500, "<html>Bearer top-secret</html>");
        SsfStreamClient client = new SsfStreamClient(scripted, () -> "token",
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        SsfStreamRequest stream = SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer top-secret",
                List.of("CaepSessionRevoked"), null);

        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(() -> client.createStream(stream))
            .satisfies((ex) -> assertThat(ex.getStatusCode()).isEqualTo(400))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("top-secret")
                // no description, which is text of the transmitter, and no code that is
                // none easyssf knows: the transmitter may put anything there
                .endsWith("failed with status 400"));
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(() -> client.createStream(stream))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("top-secret").endsWith("status 500"));
    }

    /**
     * A transmitter may quote the URL it was called with in what it says about an error,
     * or another URL of its own.
     */
    @Test
    void errorOfTheTransmitterIsQuotedWithoutTheQueryOfAUrl() {
        String quoting = "{\"error\":\"invalid_request\",\"error_description\":\"no stream at "
                + "https://idp.example/streams?stream_id=1&access_token=s3cr3t, see https://user:pw0rd@idp.example/docs\"}";
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient().respond(400, quoting);
        SsfStreamClient client = new SsfStreamClient(scripted, () -> "token",
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        assertThatExceptionOfType(SsfStreamException.class)
            .isThrownBy(() -> client.createStream(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null)))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("s3cr3t", "pw0rd", "no stream at")
                .endsWith("failed with status 400: invalid_request"));
    }

    /**
     * What a transmitter puts where an error code belongs is taken if it is a code that
     * is known. A header of one word that it echoes there is none.
     */
    @Test
    void echoedCredentialWhereACodeBelongsIsNotQuoted() {
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient().respond(400, "{\"err\":\"push-credential-123\"}")
            .respond(400, "{\"error\":\"invalid_request\",\"err\":\"push-credential-123\"}");
        SsfStreamClient client = new SsfStreamClient(scripted, () -> "token",
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        SsfStreamRequest stream = SsfStreamRequest.push(PUSH_ENDPOINT, "push-credential-123",
                List.of("CaepSessionRevoked"), null);
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(() -> client.createStream(stream))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("push-credential").endsWith("status 400"));
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(() -> client.createStream(stream))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("push-credential")
                .endsWith("status 400: invalid_request"));
    }

    /**
     * A transmitter of easyssf keeps the error code a receiver refuses a SET with if it
     * is one it knows. The codes of this receiver are among them.
     */
    @Test
    void errorCodesOfTheReceiverAreKnownToATransmitterOfEasyssf() throws Exception {
        for (java.lang.reflect.Field code : org.easyssf.receiver.set.SsfSetVerificationException.class.getFields()) {
            if (java.lang.reflect.Modifier.isStatic(code.getModifiers()) && code.getType() == String.class) {
                String value = (String) code.get(null);
                assertThat(org.easyssf.core.SsfDeliveryProtocol.knownErrorCode(value)).as(code.getName())
                    .isEqualTo(value);
            }
        }
    }

    @Test
    void rejectedAccessTokenIsNotSentAgainWhenThereIsNoOther() {
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient().respond(401, null);
        SsfStreamClient client = new SsfStreamClient(scripted, () -> "configured-token",
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(client::getStreams)
            .satisfies((ex) -> assertThat(ex.getStatusCode()).isEqualTo(401));
        assertThat(scripted.requests()).hasSize(1);
    }

    /**
     * A token provider of an application or an integration may throw an exception of
     * easyssf with words of its own. They are not the words of easyssf, wherever the
     * provider is from, and are not put into what the registration logs and shows.
     */
    @Test
    void failureOfATokenProviderThatIsNotTheOneOfEasyssfIsNamedByItsType() {
        SsfStreamClient client = new SsfStreamClient(new ScriptedSsfHttpClient(), () -> {
            throw new org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException(
                    "POST https://auth.example/token?key=provider-secret", null);
        }, new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(client::getStreams)
            .withMessage("Stream management request (GET) failed: "
                    + "org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException")
            .satisfies((ex) -> assertThat(ex.getStatusCode()).isZero());
    }

    /**
     * The provider of easyssf says what went wrong at the token endpoint, without what
     * may be a secret; a subclass of it is somebody else's.
     */
    @Test
    void failureOfTheTokenProviderOfEasyssfIsSaidInItsWords() {
        var failure = new org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException("the words", null);
        var builtIn = new org.easyssf.receiver.transmitter.ClientCredentialsSsfTransmitterTokenProvider(http,
                java.net.URI.create("https://auth.example/token"), "client", "secret");
        assertThat(org.easyssf.receiver.transmitter.SsfTransmitterTokenProvider.reasonOf(builtIn, failure))
            .isEqualTo("the words");
        var subclass = new org.easyssf.receiver.transmitter.ClientCredentialsSsfTransmitterTokenProvider(http,
                java.net.URI.create("https://auth.example/token"), "client", "secret") {
        };
        assertThat(org.easyssf.receiver.transmitter.SsfTransmitterTokenProvider.reasonOf(subclass, failure))
            .isEqualTo("org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException");
    }

    @Test
    void refusesStreamCreatedWithAnotherIssuer() {
        transmitter.setStreamIssuer("https://other.example");
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class)
            .isThrownBy(
                    () -> this.streamClient.createStream(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null)))
            .satisfies((ex) -> assertThat(ex.getStream().streamId())
                .isEqualTo(transmitter.streams().get(0).get("stream_id")))
            // the issuer it returned is text of the transmitter and is not quoted
            .withMessageContaining("with another issuer than")
            .withMessageNotContaining("other.example")
            .satisfies((ex) -> assertThat(ex.getStream().issuer()).contains("other.example"));
    }

    @Test
    void registrarDeletesStreamCreatedWithAnotherIssuerAndGivesUp() {
        transmitter.setStreamIssuer("https://other.example");
        SsfStreamRegistrar registrar = registrar(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setInitialRetryDelay(Duration.ofMillis(50));
        registrar.start();
        try {
            await().atMost(Duration.ofSeconds(5))
                .until(() -> transmitter.tokenRequests() > 0 && transmitter.streams().isEmpty());
            await().during(Duration.ofMillis(300)).until(() -> transmitter.streams().isEmpty());
        }
        finally {
            registrar.stop();
        }
        assertThat(this.receiverStream.getStreamId()).isNull();
    }

    @Test
    void refusesExistingStreamsWithAnotherIssuer() {
        transmitter.setStreamIssuer("https://other.example");
        Map<String, Object> existing = transmitter
            .addStream(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null).claims());
        String streamId = (String) existing.get("stream_id");
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class)
            .isThrownBy(() -> this.streamClient.getStream(streamId));
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class)
            .isThrownBy(() -> this.streamClient.getStreams());
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class).isThrownBy(
                () -> this.streamClient.updateStream(streamId, SsfStreamRequest.builder().description("x").build()));
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class).isThrownBy(() -> this.streamClient
            .replaceStream(streamId, SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null)));
    }

    @Test
    void registrarGivesUpOnExistingStreamWithAnotherIssuerWithoutDeletingIt() {
        transmitter.setStreamIssuer("https://other.example");
        Map<String, Object> existing = transmitter
            .addStream(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null).claims());
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forExistingStream(this.streamClient, this.receiverStream,
                (String) existing.get("stream_id"));
        registrar.setInitialRetryDelay(Duration.ofMillis(50));
        registrar.start();
        try {
            await().atMost(Duration.ofSeconds(5)).until(() -> registrar.getState() == SsfStreamRegistrar.State.FAILED);
        }
        finally {
            registrar.stop();
        }
        assertThat(registrar.getLastError()).contains("with another issuer than").doesNotContain("other.example");
        assertThat(this.receiverStream.getStreamId()).isNull();
        // the stream is not this registrar's to delete
        assertThat(transmitter.streams()).hasSize(1);
    }

    @Test
    void registrarStartIsIdempotentAndStopEndsTheRegistration() {
        transmitter.setAvailable(false);
        Set<Thread> callers = ConcurrentHashMap.newKeySet();
        AtomicInteger calls = new AtomicInteger();
        SsfHttpClient recording = (request) -> {
            callers.add(Thread.currentThread());
            calls.incrementAndGet();
            return http.execute(request);
        };
        SsfStreamClient client = new SsfStreamClient(recording, () -> TestTransmitter.ACCESS_TOKEN,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(client, this.receiverStream,
                SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setInitialRetryDelay(Duration.ofMillis(20));
        registrar.start();
        registrar.start();
        assertThat(registrar.isRunning()).isTrue();
        await().atMost(Duration.ofSeconds(5)).until(() -> calls.get() >= 3);
        // the retries all come from the one registration thread
        assertThat(callers).hasSize(1);

        registrar.stop();
        registrar.stop();
        assertThat(registrar.isRunning()).isFalse();
        int callsAtStop = calls.get();
        await().during(Duration.ofMillis(200)).until(() -> calls.get() == callsAtStop);
        assertThat(this.receiverStream.getStreamId()).isNull();
    }

    @Test
    void registrationThatCompletesAfterStopPublishesNothing() throws Exception {
        CountDownLatch streamsRequested = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // an HTTP client that outlives the interrupt of stop(), as one that swallows
        // interrupts would, and completes the registration afterwards
        SsfHttpClient slow = (request) -> {
            if (request.uri().getPath().endsWith("/streams") && "GET".equals(request.method())) {
                streamsRequested.countDown();
                boolean released = false;
                while (!released) {
                    try {
                        release.await();
                        released = true;
                    }
                    catch (InterruptedException ex) {
                        // keeps waiting, the interrupt is swallowed
                    }
                }
            }
            return http.execute(request);
        };
        SsfStreamClient client = new SsfStreamClient(slow, () -> TestTransmitter.ACCESS_TOKEN,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        List<SsfStreamConfiguration> registered = new ArrayList<>();
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(client, this.receiverStream,
                SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setDeleteOnShutdown(true);
        registrar.addListener(registered::add);
        registrar.start();
        assertThat(streamsRequested.await(5, TimeUnit.SECONDS)).isTrue();

        Thread stopping = Thread.ofVirtual().start(registrar::stop);
        // stop() waits for the registration, which completes only once released
        await().during(Duration.ofMillis(200)).until(stopping::isAlive);
        release.countDown();
        stopping.join(Duration.ofSeconds(10));
        assertThat(stopping.isAlive()).isFalse();

        // the stream created on the way is deleted, as it would have been on shutdown
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.streams().isEmpty());
        assertThat(registered).isEmpty();
        assertThat(this.receiverStream.getStreamId()).isNull();
        assertThat(registrar.getState()).isNotEqualTo(SsfStreamRegistrar.State.REGISTERED);
    }

    @Test
    void stopWaitsForAPublicationInProgressAndDeletesTheStreamItPublished() throws Exception {
        CountDownLatch publishing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<SsfStreamConfiguration> registered = new ArrayList<>();
        SsfStreamRegistrar registrar = registrar(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setDeleteOnShutdown(true);
        registrar.addListener((stream) -> {
            // the registration passed its check and is publishing when stop() is called
            registered.add(stream);
            publishing.countDown();
            try {
                release.await();
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        registrar.start();
        assertThat(publishing.await(5, TimeUnit.SECONDS)).isTrue();

        Thread stopping = Thread.ofVirtual().start(registrar::stop);
        await().during(Duration.ofMillis(200)).until(stopping::isAlive);
        assertThat(transmitter.streams()).hasSize(1);
        release.countDown();
        stopping.join(Duration.ofSeconds(10));
        assertThat(stopping.isAlive()).isFalse();

        // the publication completed before stop() went on, so the stream it published is
        // the one stop() deleted
        assertThat(registered).hasSize(1);
        assertThat(this.receiverStream.getStreamId()).isEqualTo(registered.get(0).streamId());
        assertThat(transmitter.streams()).isEmpty();
    }

    @Test
    void registrationThatOutlivesItsStopLeavesTheStreamToTheRegistrationThatFollowed() throws Exception {
        CountDownLatch created = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // the transmitter created the stream, but the client does not return, and does
        // not
        // care for the interrupt of stop() either
        SsfHttpClient stuck = (request) -> {
            var response = http.execute(request);
            if ("POST".equals(request.method()) && request.uri().getPath().endsWith("/streams")) {
                created.countDown();
                boolean released = false;
                while (!released) {
                    try {
                        release.await();
                        released = true;
                    }
                    catch (InterruptedException ex) {
                        // keeps waiting
                    }
                }
            }
            return response;
        };
        SsfStreamClient client = new SsfStreamClient(stuck, () -> TestTransmitter.ACCESS_TOKEN,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        List<SsfStreamConfiguration> registered = new ArrayList<>();
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(client, this.receiverStream,
                SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setDeleteOnShutdown(true);
        registrar.setStopTimeout(STOP_TIMEOUT);
        registrar.addListener(registered::add);
        registrar.start();
        assertThat(created.await(5, TimeUnit.SECONDS)).isTrue();
        String streamId = (String) transmitter.streams().get(0).get("stream_id");

        // stop() gives the first registration up after its timeout, start() begins a
        // second
        // one, which finds the stream the first created and adopts it
        long stopping = System.nanoTime();
        registrar.stop();
        assertThat(Duration.ofNanos(System.nanoTime() - stopping)).isGreaterThanOrEqualTo(STOP_TIMEOUT);
        registrar.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        assertThat(this.receiverStream.getStreamId()).isEqualTo(streamId);

        // the first registration returns at last: it neither publishes nor deletes the
        // stream the second one uses
        release.countDown();
        await().during(Duration.ofMillis(300)).until(() -> transmitter.streams().size() == 1);
        assertThat(registered).hasSize(1);
        assertThat(registrar.getState()).isEqualTo(SsfStreamRegistrar.State.REGISTERED);

        registrar.stop();
        assertThat(transmitter.streams()).isEmpty();
    }

    @Test
    void registrationThatOutlivesItsStopDeletesTheStreamItCreatedAfterTheNextOnePublished() throws Exception {
        transmitter.setSeveralStreamsAllowed(true);
        CountDownLatch discovered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // the first registration stalls after it looked for streams and found none, and
        // does not care for the interrupt of stop() either
        SsfHttpClient stuck = (request) -> {
            var response = http.execute(request);
            if ("GET".equals(request.method()) && request.uri().getPath().endsWith("/streams")
                    && discovered.getCount() > 0) {
                discovered.countDown();
                boolean released = false;
                while (!released) {
                    try {
                        release.await();
                        released = true;
                    }
                    catch (InterruptedException ex) {
                        // keeps waiting
                    }
                }
            }
            return response;
        };
        SsfStreamClient client = new SsfStreamClient(stuck, () -> TestTransmitter.ACCESS_TOKEN,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(client, this.receiverStream,
                SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setDeleteOnShutdown(true);
        registrar.setStopTimeout(STOP_TIMEOUT);
        registrar.start();
        assertThat(discovered.await(5, TimeUnit.SECONDS)).isTrue();

        // stop() gives the first registration up, the second finds no stream and creates
        // one
        registrar.stop();
        registrar.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        String published = this.receiverStream.getStreamId();

        // the first registration goes on to create a stream of its own, which nobody uses
        release.countDown();
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.streams().size() == 1);
        await().during(Duration.ofMillis(300)).until(() -> transmitter.streams().size() == 1);
        assertThat(transmitter.streams().get(0).get("stream_id")).isEqualTo(published);
        assertThat(this.receiverStream.getStreamId()).isEqualTo(published);

        registrar.stop();
        assertThat(transmitter.streams()).isEmpty();
    }

    @Test
    void streamAStoppedRegistrationLeavesIsAdoptedByTheNextOneAndNotMistakenForAnEarlierOne() throws Exception {
        // a first registration published a stream and stop() deleted it; the receiver
        // still
        // remembers that stream, which must not pass for the one the next registration
        // uses
        AtomicBoolean stallCreate = new AtomicBoolean();
        CountDownLatch created = new CountDownLatch(1);
        CountDownLatch releaseCreate = new CountDownLatch(1);
        AtomicBoolean stallDiscovery = new AtomicBoolean();
        CountDownLatch discovered = new CountDownLatch(1);
        CountDownLatch releaseDiscovery = new CountDownLatch(1);
        SsfHttpClient stuck = (request) -> {
            var response = http.execute(request);
            if ("POST".equals(request.method()) && request.uri().getPath().endsWith("/streams")
                    && stallCreate.getAndSet(false)) {
                created.countDown();
                awaitIgnoringInterrupts(releaseCreate);
            }
            if ("GET".equals(request.method()) && request.uri().getPath().endsWith("/streams")
                    && stallDiscovery.getAndSet(false)) {
                discovered.countDown();
                awaitIgnoringInterrupts(releaseDiscovery);
            }
            return response;
        };
        SsfStreamClient client = new SsfStreamClient(stuck, () -> TestTransmitter.ACCESS_TOKEN,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(client, this.receiverStream,
                SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setDeleteOnShutdown(true);
        registrar.setStopTimeout(STOP_TIMEOUT);
        registrar.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        String earlier = this.receiverStream.getStreamId();
        registrar.stop();
        assertThat(transmitter.streams()).isEmpty();
        assertThat(this.receiverStream.getStreamId()).isEqualTo(earlier);

        // the second registration creates a stream and stalls; stop() gives it up and the
        // third finds that stream, and stalls before it publishes it
        stallCreate.set(true);
        registrar.start();
        assertThat(created.await(5, TimeUnit.SECONDS)).isTrue();
        String streamId = (String) transmitter.streams().get(0).get("stream_id");
        registrar.stop();
        stallDiscovery.set(true);
        registrar.start();
        assertThat(discovered.await(5, TimeUnit.SECONDS)).isTrue();

        // the second returns now: the third has not published, so the stream is left to
        // it,
        // not deleted for differing from the stream of the first
        releaseCreate.countDown();
        await().during(Duration.ofMillis(300)).until(() -> transmitter.streams().size() == 1);
        releaseDiscovery.countDown();
        await().atMost(Duration.ofSeconds(5)).until(() -> streamId.equals(this.receiverStream.getStreamId()));
        assertThat(transmitter.streams()).hasSize(1);
        assertThat(registrar.getState()).isEqualTo(SsfStreamRegistrar.State.REGISTERED);

        registrar.stop();
        assertThat(transmitter.streams()).isEmpty();
    }

    @Test
    void streamAStoppedRegistrationCreatesAfterTheNextOneLookedIsDeletedOnceTheNextOnePublished() throws Exception {
        transmitter.setSeveralStreamsAllowed(true);
        // the first registration stalls after it looked and found no stream; the second
        // finds none either, creates a stream and stalls before it publishes; the first
        // then creates a stream nobody will adopt
        CountDownLatch discovered = new CountDownLatch(1);
        CountDownLatch releaseDiscovery = new CountDownLatch(1);
        AtomicBoolean stallCreate = new AtomicBoolean();
        CountDownLatch created = new CountDownLatch(1);
        CountDownLatch releaseCreate = new CountDownLatch(1);
        SsfHttpClient stuck = (request) -> {
            var response = http.execute(request);
            if ("GET".equals(request.method()) && request.uri().getPath().endsWith("/streams")
                    && discovered.getCount() > 0) {
                discovered.countDown();
                awaitIgnoringInterrupts(releaseDiscovery);
            }
            if ("POST".equals(request.method()) && request.uri().getPath().endsWith("/streams")
                    && stallCreate.getAndSet(false)) {
                created.countDown();
                awaitIgnoringInterrupts(releaseCreate);
            }
            return response;
        };
        SsfStreamClient client = new SsfStreamClient(stuck, () -> TestTransmitter.ACCESS_TOKEN,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(client, this.receiverStream,
                SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setDeleteOnShutdown(true);
        registrar.setStopTimeout(STOP_TIMEOUT);
        registrar.start();
        assertThat(discovered.await(5, TimeUnit.SECONDS)).isTrue();
        registrar.stop();
        stallCreate.set(true);
        registrar.start();
        assertThat(created.await(5, TimeUnit.SECONDS)).isTrue();
        String published = (String) transmitter.streams().get(0).get("stream_id");

        // the first creates its stream while the second has not published
        releaseDiscovery.countDown();
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.streams().size() == 2);
        await().during(Duration.ofMillis(300)).until(() -> transmitter.streams().size() == 2);

        // the second publishes its own stream: the other one is an orphan and goes
        releaseCreate.countDown();
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.streams().size() == 1);
        assertThat(transmitter.streams().get(0).get("stream_id")).isEqualTo(published);
        assertThat(this.receiverStream.getStreamId()).isEqualTo(published);

        registrar.stop();
        assertThat(transmitter.streams()).isEmpty();
    }

    @Test
    void streamWhoseDeletionIsUnderWayIsNotAdoptedByTheNextRegistration() throws Exception {
        // the first registration stalls after it looked and found no stream; the second
        // creates a stream and publishes it; the first then creates an orphan and deletes
        // it,
        // which the transmitter takes its time for; the registrar is restarted meanwhile
        transmitter.setSeveralStreamsAllowed(true);
        CountDownLatch discovered = new CountDownLatch(1);
        CountDownLatch releaseDiscovery = new CountDownLatch(1);
        AtomicReference<String> second = new AtomicReference<>();
        AtomicReference<String> orphan = new AtomicReference<>();
        CountDownLatch deleting = new CountDownLatch(1);
        CountDownLatch releaseDelete = new CountDownLatch(1);
        SsfHttpClient stuck = (request) -> {
            if ("GET".equals(request.method()) && request.uri().getPath().endsWith("/streams")
                    && discovered.getCount() > 0) {
                var response = http.execute(request);
                discovered.countDown();
                awaitIgnoringInterrupts(releaseDiscovery);
                return response;
            }
            // the delete of the orphan, the only stream deleted while the second is in
            // use
            if ("DELETE".equals(request.method()) && second.get() != null
                    && !request.uri().getQuery().contains(second.get()) && deleting.getCount() > 0) {
                orphan.set(request.uri().getQuery().replaceAll(".*stream_id=([^&]*).*", "$1"));
                deleting.countDown();
                awaitIgnoringInterrupts(releaseDelete);
            }
            return http.execute(request);
        };
        SsfStreamClient client = new SsfStreamClient(stuck, () -> TestTransmitter.ACCESS_TOKEN,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        List<SsfStreamConfiguration> registered = new ArrayList<>();
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(client, this.receiverStream,
                SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setDeleteOnShutdown(true);
        registrar.setStopTimeout(STOP_TIMEOUT);
        registrar.setInitialRetryDelay(Duration.ofMillis(50));
        registrar.addListener(registered::add);
        registrar.start();
        assertThat(discovered.await(5, TimeUnit.SECONDS)).isTrue();
        registrar.stop();
        registrar.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        second.set(this.receiverStream.getStreamId());

        // the first creates its stream, an orphan, and gets stuck deleting it
        releaseDiscovery.countDown();
        assertThat(deleting.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(transmitter.streams()).hasSize(2);

        // restarted while the orphan still exists: the third registration finds it and
        // must not adopt it, it creates a stream of its own instead
        registrar.stop();
        assertThat(transmitter.streams()).hasSize(1);
        registrar.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> registered.size() == 2);
        String third = this.receiverStream.getStreamId();
        assertThat(third).isNotEqualTo(orphan.get()).isNotEqualTo(second.get());

        releaseDelete.countDown();
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.streams().size() == 1);
        assertThat(transmitter.streams().get(0).get("stream_id")).isEqualTo(third);

        registrar.stop();
        assertThat(transmitter.streams()).isEmpty();
    }

    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        boolean released = false;
        while (!released) {
            try {
                latch.await();
                released = true;
            }
            catch (InterruptedException ex) {
                // a client that does not care for the interrupt of stop()
            }
        }
    }

    @Test
    void obtainsNewAccessTokenWhenTheTransmitterRejectsTheCurrentOne() {
        SsfStreamClient client = new SsfStreamClient(http, this.tokenProvider,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http));
        assertThat(client.getStreams()).isEmpty();
        int tokenRequests = transmitter.tokenRequests();

        transmitter.expireAccessTokens();

        assertThat(client.getStreams()).isEmpty();
        assertThat(transmitter.tokenRequests()).isEqualTo(tokenRequests + 1);
    }

    @Test
    void registrarCreatesStream() {
        SsfStreamConfiguration stream = registrar(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null))
            .register();
        assertThat(transmitter.streams()).hasSize(1);
        assertThat(stream.deliveryEndpointUrl()).hasToString(transmitter.pollUri());
        assertThat(this.receiverStream.getStreamId()).isEqualTo(stream.streamId());
        assertThat(this.receiverStream.getAudience())
            .containsExactly(TestTransmitter.CLIENT_ID + "/" + stream.streamId());
    }

    @Test
    void registrarTellsItsListenersOnceTheStreamIsRegistered() {
        List<SsfStreamConfiguration> registered = new ArrayList<>();
        SsfStreamRegistrar registrar = registrar(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.addListener((stream) -> {
            throw new IllegalStateException("a failing listener does not keep the others from being told");
        });
        registrar.addListener(registered::add);
        SsfStreamConfiguration stream = registrar.register();
        assertThat(registered).containsExactly(stream);
        assertThat(this.receiverStream.getStreamId()).isEqualTo(stream.streamId());
    }

    @Test
    void registrarReusesExistingStream() {
        SsfStreamRequest desired = SsfStreamRequest.push(PUSH_ENDPOINT, null,
                List.of("CaepSessionRevoked", "CaepCredentialChange"), null);
        String streamId = registrar(desired).register().streamId();
        assertThat(registrar(desired).register().streamId()).isEqualTo(streamId);
        assertThat(transmitter.streams()).hasSize(1);
    }

    @Test
    void registrarSendsAChangedAuthorizationHeaderToTheExistingStream() {
        // the transmitter does not return the header, so the receiver cannot tell
        // whether the one it expects now is the one the transmitter sends
        String streamId = registrar(
                SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer old", List.of("CaepSessionRevoked"), null))
            .register()
            .streamId();
        assertThat(transmitter.pushAuthorizationHeader(streamId)).isEqualTo("Bearer old");

        SsfStreamConfiguration stream = registrar(
                SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer new", List.of("CaepSessionRevoked"), null))
            .register();

        assertThat(stream.streamId()).isEqualTo(streamId);
        assertThat(transmitter.pushAuthorizationHeader(streamId)).isEqualTo("Bearer new");
        assertThat(transmitter.streams()).hasSize(1);
    }

    @Test
    void registrarUpdatesRequestedEventsOfExistingStream() {
        String streamId = registrar(SsfStreamRequest.push(PUSH_ENDPOINT, null, List.of("CaepSessionRevoked"), null))
            .register()
            .streamId();
        SsfStreamConfiguration stream = registrar(
                SsfStreamRequest.push(PUSH_ENDPOINT, null, List.of("CaepSessionRevoked", "CaepCredentialChange"), null))
            .register();
        assertThat(stream.streamId()).isEqualTo(streamId);
        assertThat(stream.eventsRequested()).containsExactlyInAnyOrder(SsfEventTypes.CAEP_SESSION_REVOKED,
                SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
    }

    @Test
    void registrarSendsAChangedAdditionalPropertyToTheExistingStream() {
        SsfStreamRequest desired = SsfStreamRequest.push(PUSH_ENDPOINT, null, List.of("CaepSessionRevoked"), null);
        String streamId = registrar(desired.withProperty("https://vendor.example/priority", "low")).register()
            .streamId();

        SsfStreamConfiguration stream = registrar(desired.withProperty("https://vendor.example/priority", "high"))
            .register();

        assertThat(stream.streamId()).isEqualTo(streamId);
        assertThat(transmitter.streams()).hasSize(1);
        assertThat(transmitter.streams().getFirst()).containsEntry("https://vendor.example/priority", "high");
    }

    @Test
    void registrarChangesDeliveryOfTheOnlyStreamTheTransmitterAllows() {
        String streamId = registrar(SsfStreamRequest.push(PUSH_ENDPOINT, null, List.of("CaepSessionRevoked"), null))
            .register()
            .streamId();
        SsfStreamConfiguration stream = registrar(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null))
            .register();
        assertThat(stream.streamId()).isEqualTo(streamId);
        assertThat(stream.deliveryMethod()).isEqualTo(SsfDeliveryMethod.POLL.uri());
        assertThat(stream.deliveryEndpointUrl()).hasToString(transmitter.pollUri());
        assertThat(transmitter.streams()).hasSize(1);
    }

    @Test
    void registrarLooksUpStreamCreatedAtTheTransmitter() {
        Map<String, Object> existing = transmitter
            .addStream(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null).claims());
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forExistingStream(this.streamClient, this.receiverStream,
                (String) existing.get("stream_id"));
        assertThat(registrar.register().deliveryEndpointUrl()).hasToString(transmitter.pollUri());
        assertThat(this.receiverStream.getStreamId()).isEqualTo(existing.get("stream_id"));
    }

    @Test
    void registrarRetriesInTheBackgroundUntilTheTransmitterAnswers() {
        transmitter.setAvailable(false);
        SsfStreamRegistrar registrar = registrar(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setInitialRetryDelay(Duration.ofMillis(50));
        registrar.start();
        try {
            await().during(Duration.ofMillis(200)).until(() -> this.receiverStream.getStreamId() == null);
            transmitter.setAvailable(true);
            await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        }
        finally {
            registrar.stop();
        }
        assertThat(transmitter.streams()).hasSize(1);
    }

    @Test
    void registrarDeletesManagedStreamOnShutdownIfAsked() {
        SsfStreamRegistrar registrar = registrar(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        registrar.setDeleteOnShutdown(true);
        registrar.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        registrar.stop();
        assertThat(transmitter.streams()).isEmpty();
    }

    private SsfStreamRegistrar registrar(SsfStreamRequest desired) {
        return SsfStreamRegistrar.forManagedStream(this.streamClient, this.receiverStream, desired);
    }

}
