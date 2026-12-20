package org.easyssf.receiver.stream;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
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
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.receiver.http.JdkSsfHttpClient;
import org.easyssf.receiver.http.ScriptedSsfHttpClient;
import org.easyssf.receiver.http.SsfHttpClient;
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

    private static final SsfStreamConfiguration POLL = SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null);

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

        SsfStreamConfiguration created = this.streamClient.createStream(
                SsfStreamConfiguration.push(PUSH_ENDPOINT, "Bearer secret", List.of("CaepSessionRevoked"), "test"));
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
                Map.of("events_requested", List.of(SsfEventTypes.CAEP_CREDENTIAL_CHANGE)));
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
        SsfStreamConfiguration stream = SsfStreamConfiguration.push(PUSH_ENDPOINT, "Bearer top-secret",
                List.of("CaepSessionRevoked"), null);

        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(() -> client.createStream(stream))
            .satisfies((ex) -> assertThat(ex.getStatusCode()).isEqualTo(400))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("top-secret")
                .contains("failed with status 400: invalid_delivery, cannot push with '***'"));
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(() -> client.createStream(stream))
            .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("top-secret").endsWith("status 500"));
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

    @Test
    void refusesStreamCreatedWithAnotherIssuer() {
        transmitter.setStreamIssuer("https://other.example");
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class).isThrownBy(
                () -> this.streamClient.createStream(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null)))
            .satisfies((ex) -> assertThat(ex.getStream().streamId())
                .isEqualTo(transmitter.streams().get(0).get("stream_id")))
            .withMessageContaining("https://other.example");
    }

    @Test
    void registrarDeletesStreamCreatedWithAnotherIssuerAndGivesUp() {
        transmitter.setStreamIssuer("https://other.example");
        SsfStreamRegistrar registrar = registrar(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
            .addStream(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null).claims());
        String streamId = (String) existing.get("stream_id");
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class)
            .isThrownBy(() -> this.streamClient.getStream(streamId));
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class)
            .isThrownBy(() -> this.streamClient.getStreams());
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class)
            .isThrownBy(() -> this.streamClient.updateStream(streamId, Map.of("description", "x")));
        assertThatExceptionOfType(SsfStreamIssuerMismatchException.class).isThrownBy(() -> this.streamClient
            .replaceStream(streamId, SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null)));
    }

    @Test
    void registrarGivesUpOnExistingStreamWithAnotherIssuerWithoutDeletingIt() {
        transmitter.setStreamIssuer("https://other.example");
        Map<String, Object> existing = transmitter
            .addStream(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null).claims());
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
        assertThat(registrar.getLastError()).contains("https://other.example");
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
                SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
                SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
        SsfStreamRegistrar registrar = registrar(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
                SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
                SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
                SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
                SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
                SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
        SsfStreamConfiguration stream = registrar(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null))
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
        SsfStreamRegistrar registrar = registrar(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
        SsfStreamConfiguration desired = SsfStreamConfiguration.push(PUSH_ENDPOINT, null,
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
                SsfStreamConfiguration.push(PUSH_ENDPOINT, "Bearer old", List.of("CaepSessionRevoked"), null))
            .register()
            .streamId();
        assertThat(transmitter.pushAuthorizationHeader(streamId)).isEqualTo("Bearer old");

        SsfStreamConfiguration stream = registrar(
                SsfStreamConfiguration.push(PUSH_ENDPOINT, "Bearer new", List.of("CaepSessionRevoked"), null))
            .register();

        assertThat(stream.streamId()).isEqualTo(streamId);
        assertThat(transmitter.pushAuthorizationHeader(streamId)).isEqualTo("Bearer new");
        assertThat(transmitter.streams()).hasSize(1);
    }

    @Test
    void registrarUpdatesRequestedEventsOfExistingStream() {
        String streamId = registrar(
                SsfStreamConfiguration.push(PUSH_ENDPOINT, null, List.of("CaepSessionRevoked"), null))
            .register()
            .streamId();
        SsfStreamConfiguration stream = registrar(SsfStreamConfiguration.push(PUSH_ENDPOINT, null,
                List.of("CaepSessionRevoked", "CaepCredentialChange"), null))
            .register();
        assertThat(stream.streamId()).isEqualTo(streamId);
        assertThat(stream.eventsRequested()).containsExactlyInAnyOrder(SsfEventTypes.CAEP_SESSION_REVOKED,
                SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
    }

    @Test
    void registrarChangesDeliveryOfTheOnlyStreamTheTransmitterAllows() {
        String streamId = registrar(
                SsfStreamConfiguration.push(PUSH_ENDPOINT, null, List.of("CaepSessionRevoked"), null))
            .register()
            .streamId();
        SsfStreamConfiguration stream = registrar(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null))
            .register();
        assertThat(stream.streamId()).isEqualTo(streamId);
        assertThat(stream.deliveryMethod()).isEqualTo(SsfDeliveryMethod.POLL.uri());
        assertThat(stream.deliveryEndpointUrl()).hasToString(transmitter.pollUri());
        assertThat(transmitter.streams()).hasSize(1);
    }

    @Test
    void registrarLooksUpStreamCreatedAtTheTransmitter() {
        Map<String, Object> existing = transmitter
            .addStream(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null).claims());
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forExistingStream(this.streamClient, this.receiverStream,
                (String) existing.get("stream_id"));
        assertThat(registrar.register().deliveryEndpointUrl()).hasToString(transmitter.pollUri());
        assertThat(this.receiverStream.getStreamId()).isEqualTo(existing.get("stream_id"));
    }

    @Test
    void registrarRetriesInTheBackgroundUntilTheTransmitterAnswers() {
        transmitter.setAvailable(false);
        SsfStreamRegistrar registrar = registrar(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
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
        SsfStreamRegistrar registrar = registrar(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null));
        registrar.setDeleteOnShutdown(true);
        registrar.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        registrar.stop();
        assertThat(transmitter.streams()).isEmpty();
    }

    @Test
    void transmitterAnswersSigningAlgorithmItDoesNotSupportWith400() {
        transmitter.setSetSigningAlgs("RS256");
        assertThatExceptionOfType(SsfStreamException.class)
            .isThrownBy(() -> this.streamClient.createStream(POLL.withSetSigningAlg("ES384")))
            .satisfies((ex) -> assertThat(ex.getStatusCode()).isEqualTo(400));
        assertThat(transmitter.streams()).isEmpty();
    }

    @Test
    void registrarGivesUpOnTransmitterThatSupportsNoneOfThePreferredSigningAlgorithms() {
        transmitter.setSetSigningAlgs("RS256");
        SsfStreamRegistrar registrar = registrar(POLL, "PS384", "ES384");
        registrar.setInitialRetryDelay(Duration.ofMillis(50));
        registrar.start();
        try {
            await().atMost(Duration.ofSeconds(5)).until(() -> registrar.getState() == SsfStreamRegistrar.State.FAILED);
        }
        finally {
            registrar.stop();
        }
        assertThat(registrar.getLastError()).contains("RS256").contains("PS384");
        assertThat(transmitter.streams()).isEmpty();
        assertThat(this.receiverStream.getStreamId()).isNull();
    }

    @Test
    void registrarDeletesStreamCreatedWithAnotherSigningAlgorithmThanRequestedAndGivesUp() {
        transmitter.setSetSigningAlgs("RS256", "PS256");
        // a transmitter that signs with the algorithm of its own choice regardless
        this.streamClient = new SsfStreamClient(http, () -> TestTransmitter.ACCESS_TOKEN,
                new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http)) {
            @Override
            public SsfStreamConfiguration createStream(SsfStreamConfiguration stream) {
                return super.createStream(stream.withSetSigningAlg(null));
            }
        };
        SsfStreamRegistrar registrar = registrar(POLL, "PS256");
        assertThatExceptionOfType(SsfStreamSigningAlgorithmException.class).isThrownBy(registrar::register)
            .withMessageContaining("RS256 instead of the requested PS256");
        assertThat(transmitter.streams()).isEmpty();
        assertThat(this.receiverStream.getStreamId()).isNull();
    }

    @Test
    void registrarRequestsTheFirstPreferredSigningAlgorithmTheTransmitterSupports() {
        transmitter.setSetSigningAlgs("RS256", "PS256", "PS384");
        SsfStreamConfiguration stream = registrar(POLL, "ES384", "PS384", "RS256").register();
        assertThat(stream.setSigningAlg()).isEqualTo("PS384");
        assertThat(transmitter.streams().get(0)).containsEntry("set_signing_alg", "PS384");
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS384");

        // found again as it is: nothing changes, so there is no previous algorithm
        assertThat(registrar(POLL, "ES384", "PS384", "RS256").register().streamId()).isEqualTo(stream.streamId());
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS384");
    }

    @Test
    void registrarRequestsNoSigningAlgorithmOfTransmitterThatListsNone() {
        SsfStreamConfiguration stream = registrar(POLL, "PS256").register();
        assertThat(stream.setSigningAlg()).isNull();
        assertThat(transmitter.streams().get(0)).doesNotContainKey("set_signing_alg");
        assertThat(this.receiverStream.getSetSigningAlgorithms()).isEmpty();
    }

    @Test
    void streamIsSignedWithTheAlgorithmTheTransmitterSelectsIfTheReceiverRequestsNone() {
        transmitter.setSetSigningAlgs("PS256", "RS256");
        assertThat(registrar(POLL).register().setSigningAlg()).isEqualTo("PS256");
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS256");
    }

    @Test
    void registrarChangesSigningAlgorithmOfExistingStreamAndAcceptsThePreviousOneForTheTransition() {
        SsfReceiverStreamTests.MutableClock clock = new SsfReceiverStreamTests.MutableClock();
        this.receiverStream.setClock(clock);
        transmitter.setSetSigningAlgs("RS256", "PS256");
        String streamId = registrar(POLL, "RS256").register().streamId();
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("RS256");

        SsfStreamConfiguration stream = registrar(POLL, "PS256").register();
        assertThat(stream.streamId()).isEqualTo(streamId);
        assertThat(stream.setSigningAlg()).isEqualTo("PS256");
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS256", "RS256");
        clock.advance(SsfReceiverStream.DEFAULT_SIGNING_ALGORITHM_TRANSITION);
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS256");
    }

    @Test
    void streamThatGetsItsFirstSigningAlgorithmIsNotNarrowedDownBeforeTheTransitionIsOver() {
        SsfReceiverStreamTests.MutableClock clock = new SsfReceiverStreamTests.MutableClock();
        this.receiverStream.setClock(clock);
        String streamId = registrar(POLL).register().streamId();
        // the transmitter learns to let the receiver choose
        transmitter.setSetSigningAlgs("RS256", "PS256");
        SsfStreamConfiguration stream = registrar(POLL, "PS256").register();
        assertThat(stream.streamId()).isEqualTo(streamId);
        assertThat(stream.setSigningAlg()).isEqualTo("PS256");
        assertThat(this.receiverStream.getSetSigningAlgorithms()).isEmpty();
        clock.advance(SsfReceiverStream.DEFAULT_SIGNING_ALGORITHM_TRANSITION);
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS256");
    }

    private SsfStreamRegistrar registrar(SsfStreamConfiguration desired, String... signingAlgorithms) {
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(this.streamClient, this.receiverStream,
                desired);
        if (signingAlgorithms.length > 0) {
            // resolved anew: the tests change what the transmitter publishes
            registrar.setPreferredSigningAlgorithms(List.of(signingAlgorithms),
                    new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http)::resolve);
        }
        return registrar;
    }

}
