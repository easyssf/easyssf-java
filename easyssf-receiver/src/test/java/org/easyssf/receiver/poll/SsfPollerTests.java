package org.easyssf.receiver.poll;

import java.lang.ref.WeakReference;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.support.SsfUnicode;
import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.http.ScriptedSsfHttpClient;
import org.easyssf.receiver.metrics.MicrometerSsfReceiverMetrics;
import org.easyssf.receiver.set.InMemorySsfJtiDedupStore;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.transmitter.ClientCredentialsSsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.SsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.SsfTransmitterUriPolicy;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONObjectUtils;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.awaitility.Awaitility.await;
import static org.easyssf.core.event.SsfSubjectIdentifiers.opaque;

class SsfPollerTests {

    private static final TestTransmitter transmitter = new TestTransmitter();

    private final List<String> handled = new ArrayList<>();

    private final List<RuntimeException> failures = new ArrayList<>();

    /** runs after a SET was handled, before it is acknowledged */
    private Runnable afterHandling = () -> {
    };

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private SsfPoller poller;

    @BeforeEach
    void setUp() {
        transmitter.reset();
        transmitter.setAvailable(true);
        this.poller = poller(() -> URI.create(transmitter.pollUri()), TestTransmitter.ACCESS_TOKEN);
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
    }

    private SsfPoller poller(java.util.function.Supplier<URI> endpoint, String accessToken) {
        return poller(endpoint, () -> accessToken);
    }

    private SsfPoller poller(java.util.function.Supplier<URI> endpoint, SsfTransmitterTokenProvider tokenProvider) {
        return poller(endpoint, tokenProvider, new JdkSsfHttpClient());
    }

    private SsfPoller poller(java.util.function.Supplier<URI> endpoint, SsfTransmitterTokenProvider tokenProvider,
            SsfHttpClient http) {
        return poller(endpoint, tokenProvider, http, http);
    }

    private SsfPoller poller(java.util.function.Supplier<URI> endpoint, SsfTransmitterTokenProvider tokenProvider,
            SsfHttpClient http, SsfHttpClient verifierHttp) {
        SsfEventHandler handler = (eventContext) -> {
            if (!this.failures.isEmpty()) {
                throw this.failures.remove(0);
            }
            this.handled.add(eventContext.eventToken().jti());
            this.afterHandling.run();
        };
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(), transmitter::jwksUri,
                verifierHttp);
        MicrometerSsfReceiverMetrics metrics = new MicrometerSsfReceiverMetrics(this.meterRegistry);
        SsfSetProcessor processor = new SsfSetProcessor(verifier, new InMemorySsfJtiDedupStore(100), List.of(handler));
        processor.setMetrics(metrics);
        SsfPoller poller = new SsfPoller(http, tokenProvider, endpoint, processor);
        poller.setMetrics(metrics);
        return poller;
    }

    @Test
    void startIsIdempotentAndStopEndsThePollingThread() {
        this.poller.setInitialDelay(Duration.ofHours(1));
        this.poller.start();
        this.poller.start();
        assertThat(this.poller.isRunning()).isTrue();
        assertThat(pollerThreads()).hasSize(1);
        this.poller.stop();
        this.poller.stop();
        assertThat(this.poller.isRunning()).isFalse();
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(pollerThreads()).isEmpty());
    }

    private static List<Thread> pollerThreads() {
        return pollerThreads("easyssf-receiver-poller");
    }

    private static List<Thread> pollerThreads(String name) {
        return Thread.getAllStackTraces()
            .keySet()
            .stream()
            .filter((thread) -> thread.getName().equals(name))
            .filter(Thread::isAlive)
            .toList();
    }

    @Test
    void pollsOnTheThreadOfTheGivenFactory() {
        this.poller.setThreadFactory(Thread.ofPlatform().name("easyssf-receiver-poller-idp").daemon().factory());
        this.poller.setInitialDelay(Duration.ofHours(1));
        this.poller.start();
        assertThat(pollerThreads("easyssf-receiver-poller-idp")).hasSize(1);
        assertThat(pollerThreads()).isEmpty();
        this.poller.stop();
        await().atMost(Duration.ofSeconds(5))
            .untilAsserted(() -> assertThat(pollerThreads("easyssf-receiver-poller-idp")).isEmpty());
    }

    @Test
    void pollsOnAVirtualThreadIfTheFactoryMakesOne() {
        transmitter.setLongPollHold(Duration.ofSeconds(5));
        this.poller.setLongPolling(Duration.ofSeconds(5));
        this.poller.setThreadFactory(Thread.ofVirtual().name("easyssf-receiver-poller-virtual").factory());
        this.poller.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.pollRequests() >= 1);
        String jti = queue("session-1");
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(this.handled).containsExactly(jti));
        this.poller.stop();
        assertThat(this.poller.isRunning()).isFalse();
    }

    @Test
    void handlesAndAcknowledgesAvailableSets() {
        String first = queue("session-1");
        String second = queue("session-2");

        assertThat(this.poller.pollNow()).isEqualTo(2);

        assertThat(this.handled).containsExactly(first, second);
        assertThat(transmitter.acknowledgedSets()).containsExactly(first, second);
        assertThat(this.poller.pollNow()).isZero();
        assertThat(counter("easyssf.receiver.sets", "delivery", "poll", "outcome", "handled")).isEqualTo(2);
        assertThat(counter("easyssf.receiver.events", "delivery", "poll", "event", "CaepSessionRevoked")).isEqualTo(2);
        assertThat(this.meterRegistry.get("easyssf.receiver.poll").tag("outcome", "success").timer().count())
            .isGreaterThanOrEqualTo(2);
    }

    @Test
    void fetchesAllSetsWhenMoreAreAvailableThanFitInOneRequest() {
        List<String> queued = List.of(queue("session-1"), queue("session-2"), queue("session-3"));
        this.poller.setMaxEvents(1);

        assertThat(this.poller.pollNow()).isEqualTo(3);

        assertThat(this.handled).containsExactlyElementsOf(queued);
        assertThat(transmitter.acknowledgedSets()).containsExactlyElementsOf(queued);
    }

    @Test
    void reportsInvalidSetToTheTransmitter() {
        String valid = queue("session-1");
        transmitter.queueSet("broken", "not-a-set");

        assertThat(this.poller.pollNow()).isEqualTo(2);

        assertThat(this.handled).containsExactly(valid);
        assertThat(transmitter.acknowledgedSets()).containsExactly(valid);
        assertThat(transmitter.reportedErrors()).containsOnlyKeys("broken");
        assertThat(transmitter.reportedErrors().get("broken"))
            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.map(String.class, Object.class))
            .containsEntry("err", "invalid_request");
        assertThat(counter("easyssf.receiver.sets", "delivery", "poll", "outcome", "invalid")).isEqualTo(1);
    }

    @Test
    void reportsSetWhoseJtiDiffersFromTheKeyItIsListedUnderWithoutHandlingIt() {
        var claims = transmitter.setClaims("CaepSessionRevoked", opaque("session-1")).build();
        transmitter.queueSet("other-jti", transmitter.signSet(claims));
        String valid = queue("session-2");

        assertThat(this.poller.pollNow()).isEqualTo(2);

        // the SET is not handled, and the error names the key so that the transmitter
        // drops it
        assertThat(this.handled).containsExactly(valid);
        assertThat(transmitter.acknowledgedSets()).containsExactly(valid);
        assertThat(transmitter.reportedErrors()).containsOnlyKeys("other-jti");
        assertThat(transmitter.reportedErrors().get("other-jti"))
            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.map(String.class, Object.class))
            .containsEntry("err", "invalid_request")
            .hasEntrySatisfying("description",
                    (description) -> assertThat(description.toString()).contains(claims.getJWTID())
                        .contains("other-jti"));
        assertThat(counter("easyssf.receiver.sets", "delivery", "poll", "outcome", "invalid")).isEqualTo(1);
    }

    @Test
    void doesNotSendTheAccessTokenToAPollEndpointWithoutTls() {
        SsfPoller insecure = poller(() -> URI.create("http://transmitter.example/poll"), TestTransmitter.ACCESS_TOKEN);
        assertThatIllegalArgumentException().isThrownBy(insecure::pollNow)
            .withMessageContaining("poll endpoint")
            .withMessageContaining("must use https");
        assertThat(transmitter.pollRequests()).isZero();

        // the loopback transmitter of the tests passes, and so does any host with the
        // insecure policy
        assertThat(this.poller.pollNow()).isZero();
        assertThat(transmitter.pollRequests()).isEqualTo(1);
        insecure.setUriPolicy(SsfTransmitterUriPolicy.INSECURE);
        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(insecure::pollNow)
            .withMessageContaining("Poll request failed");
    }

    /**
     * The poll endpoint is a URL of the transmitter, which may put a token into it. What
     * says that a poll failed, or that the endpoint is refused, ends up in logs and in
     * the health of the application, and does not name the URL at all.
     */
    @Test
    void failedPollDoesNotNameThePollEndpoint() {
        SsfPoller withToken = poller(() -> URI.create("http://transmitter.example/poll?token=s3cr3t#part"),
                TestTransmitter.ACCESS_TOKEN);
        assertThatIllegalArgumentException().isThrownBy(withToken::pollNow)
            .withMessageContaining("poll endpoint")
            .withMessageNotContaining("s3cr3t")
            .withMessageNotContaining("transmitter.example");
        SsfPoller insecure = poller(() -> URI.create("http://transmitter.example/poll?token=s3cr3t"),
                TestTransmitter.ACCESS_TOKEN);
        insecure.setUriPolicy(SsfTransmitterUriPolicy.INSECURE);
        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(insecure::pollNow)
            .withMessageContaining("Poll request failed")
            .withMessageNotContaining("s3cr3t")
            .withMessageNotContaining("transmitter.example");
        assertThat(insecure.getLastPollError()).doesNotContain("s3cr3t", "transmitter.example");
        // an endpoint with user information is refused, with any policy
        SsfPoller withPassword = poller(() -> URI.create("https://user:pw0rd@transmitter.example/poll"),
                TestTransmitter.ACCESS_TOKEN);
        withPassword.setUriPolicy(SsfTransmitterUriPolicy.INSECURE);
        assertThatIllegalArgumentException().isThrownBy(withPassword::pollNow)
            .withMessageContaining("must not have user information")
            .withMessageNotContaining("pw0rd");
    }

    /**
     * The acknowledgement store is asked under a key, which is the poll endpoint where
     * the poller has no name of its transmitter. A store of the application may name that
     * key in what it throws: what is kept as the last error is its type.
     */
    @Test
    void failureOfAStoreIsKeptByItsTypeAndNotByItsMessage() {
        this.poller.setAckStore(new InMemorySsfPollAckStore() {

            @Override
            public List<SsfPendingAck> pending(String key, int limit) {
                throw new IllegalStateException("no acknowledgements for " + key + "?token=s3cr3t");
            }

        });
        assertThatIllegalStateException().isThrownBy(this.poller::pollNow);
        assertThat(this.poller.getLastPollError()).isEqualTo("java.lang.IllegalStateException");
    }

    @Test
    void doesNotFlushAcknowledgementsOnStopToAPollEndpointWithoutTls() {
        // the endpoint moves to a host without TLS while acknowledgements are pending, as
        // a
        // changed stream configuration could make it
        AtomicReference<URI> endpoint = new AtomicReference<>(URI.create(transmitter.pollUri()));
        List<URI> requested = new ArrayList<>();
        SsfHttpClient recording = (request) -> {
            requested.add(request.uri());
            return new JdkSsfHttpClient().execute(request);
        };
        SsfPoller poller = poller(endpoint::get, () -> TestTransmitter.ACCESS_TOKEN, recording);
        InMemorySsfPollAckStore acks = new InMemorySsfPollAckStore();
        poller.setAckStore(acks);
        poller.setInitialDelay(Duration.ofHours(1));
        poller.start();
        URI insecure = URI.create("http://transmitter.example/poll");
        endpoint.set(insecure);
        acks.record(insecure.toString(), SsfPendingAck.ack("jti-1"));
        assertThat(poller.getPendingAckCount()).isEqualTo(1);

        poller.stop();

        assertThat(requested).noneMatch((uri) -> "transmitter.example".equals(uri.getHost()));
        assertThat(acks.size(insecure.toString())).isEqualTo(1);
    }

    @Test
    void doesNotAcknowledgeSetThatCouldNotBeHandledSoThatItIsDeliveredAgain() {
        String jti = queue("session-1");
        this.failures.add(new IllegalStateException("store is down"));

        assertThat(this.poller.pollNow()).isEqualTo(1);
        assertThat(this.handled).isEmpty();
        assertThat(transmitter.acknowledgedSets()).isEmpty();

        assertThat(this.poller.pollNow()).isEqualTo(1);
        assertThat(this.handled).containsExactly(jti);
        assertThat(transmitter.acknowledgedSets()).containsExactly(jti);
    }

    @Test
    void obtainsNewAccessTokenWhenTheTransmitterRejectsTheCurrentOne() {
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = new ClientCredentialsSsfTransmitterTokenProvider(
                new JdkSsfHttpClient(), URI.create(transmitter.tokenUri()), TestTransmitter.CLIENT_ID,
                TestTransmitter.CLIENT_SECRET);
        SsfPoller poller = poller(() -> URI.create(transmitter.pollUri()), tokenProvider);
        assertThat(poller.pollNow()).isZero();
        String jti = queue("session-1");

        transmitter.expireAccessTokens();

        assertThat(poller.pollNow()).isEqualTo(1);
        assertThat(transmitter.acknowledgedSets()).containsExactly(jti);
    }

    @Test
    void doesNotPollWhileThePollEndpointIsUnknown() {
        queue("session-1");
        assertThat(poller(() -> null, TestTransmitter.ACCESS_TOKEN).pollNow()).isZero();
        assertThat(this.handled).isEmpty();
    }

    @Test
    void pollsSoonAfterTheEndpointBecomesKnownInsteadOfWaitingTheInterval() {
        AtomicReference<URI> endpoint = new AtomicReference<>();
        SsfPoller waiting = poller(endpoint::get, TestTransmitter.ACCESS_TOKEN);
        waiting.setInterval(Duration.ofHours(1));
        waiting.setEndpointRetry(Duration.ofMillis(100));
        String jti = queue("session-1");
        waiting.start();
        try {
            // the stream is still being registered: nothing is polled
            await().during(Duration.ofMillis(300)).untilAsserted(() -> assertThat(this.handled).isEmpty());
            // registered: the poller notices within the retry, not after the interval
            endpoint.set(URI.create(transmitter.pollUri()));
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(this.handled).containsExactly(jti));
        }
        finally {
            waiting.stop();
        }
    }

    @Test
    void wakeUpEndsThePauseAndPollsAtOnce() {
        this.poller.setInterval(Duration.ofHours(1));
        this.poller.start();
        try {
            await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.pollRequests() == 1);
            String jti = queue("session-1");
            await().during(Duration.ofMillis(300)).untilAsserted(() -> assertThat(this.handled).isEmpty());
            this.poller.wakeUp();
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(this.handled).containsExactly(jti));
        }
        finally {
            this.poller.stop();
        }
    }

    @Test
    void wakeUpDoesNothingWhileThePollerIsNotRunning() {
        queue("session-1");
        this.poller.wakeUp();
        await().during(Duration.ofMillis(300)).until(() -> transmitter.pollRequests() == 0);
        assertThat(this.handled).isEmpty();
    }

    @Test
    void reportsFailedPollRequest() {
        SsfPoller unauthenticated = poller(() -> URI.create(transmitter.pollUri()), "wrong-token");
        assertThatIllegalStateException().isThrownBy(unauthenticated::pollNow).withMessageContaining("401");
        assertThat(this.meterRegistry.get("easyssf.receiver.poll").tag("outcome", "failure").timer().count())
            .isEqualTo(1);
    }

    @Test
    void rejectedAccessTokenIsNotSentAgainWhenThereIsNoOther() {
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient().respond(401, null);
        SsfPoller unauthenticated = poller(() -> URI.create(transmitter.pollUri()), () -> "configured-token", scripted);
        assertThatIllegalStateException().isThrownBy(unauthenticated::pollNow).withMessageContaining("401");
        assertThat(scripted.requests()).hasSize(1);
    }

    /**
     * RFC 8936, section 2.3: the response is a JSON document with the member
     * {@code sets}, a JSON object that is empty if there are no SETs.
     */
    @Test
    void responseThatIsNotAPollResponseFailsThePoll() {
        for (String body : List.of("{\"sets\": []}", "{\"sets\": \"none\"}", "{\"sets\": null}", "{}",
                "{\"moreAvailable\": false}", "[]", "\"ok\"", "", "<html>Welcome</html>")) {
            ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient().respond(200, body);
            SsfPoller poller = poller(() -> URI.create(transmitter.pollUri()), () -> "token", scripted);
            assertThatIllegalStateException().as(body).isThrownBy(poller::pollNow).withMessageContaining("RFC 8936");
            assertThat(poller.getLastSuccessfulPollAt()).as(body).isNull();
            assertThat(poller.getLastPollError()).as(body).contains("RFC 8936");
        }
        assertThat(this.meterRegistry.get("easyssf.receiver.poll").tag("outcome", "failure").timer().count())
            .isEqualTo(9);
        assertThat(this.meterRegistry.find("easyssf.receiver.poll").tag("outcome", "success").timer()).isNull();
    }

    @Test
    void emptyResponseCountsAsNoSetsOnlyWhereTheReceiverWasToldSo() {
        for (String body : List.of("", "  ", "{}", "{\"moreAvailable\": false}")) {
            ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient().respond(200, body);
            SsfPoller poller = poller(() -> URI.create(transmitter.pollUri()), () -> "token", scripted);
            poller.setAllowEmptyResponse(true);
            assertThat(poller.pollNow()).as(body).isZero();
            assertThat(poller.getLastSuccessfulPollAt()).as(body).isNotNull();
            assertThat(poller.getLastPollError()).as(body).isNull();
        }
        // what is there has to be right all the same
        for (String body : List.of("{\"sets\": []}", "{\"sets\": \"none\"}", "{\"sets\": null}", "[]", "\"ok\"",
                "<html>Welcome</html>")) {
            ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient().respond(200, body);
            SsfPoller poller = poller(() -> URI.create(transmitter.pollUri()), () -> "token", scripted);
            poller.setAllowEmptyResponse(true);
            assertThatIllegalStateException().as(body).isThrownBy(poller::pollNow).withMessageContaining("RFC 8936");
        }
    }

    @Test
    void acknowledgementsStayPendingWhenTheResponseIsNotAPollResponse() {
        var claims = transmitter.setClaims("CaepSessionRevoked", opaque("session-1")).build();
        String jti = claims.getJWTID();
        String set = transmitter.signSet(claims);
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient()
            .respond(200, JSONObjectUtils.toJSONString(Map.of("sets", Map.of(jti, set))))
            // the answer to the request that carries the acknowledgement
            .respond(200, "{\"sets\": []}")
            .respond(200, "{\"sets\": {}}");
        // the keys of the transmitter come from the transmitter, the poll responses from
        // the script
        SsfPoller poller = poller(() -> URI.create(transmitter.pollUri()), () -> "token", scripted,
                new JdkSsfHttpClient());

        assertThatIllegalStateException().isThrownBy(poller::pollNow).withMessageContaining("RFC 8936");
        assertThat(this.handled).containsExactly(jti);
        // whether the transmitter took the acknowledgement is not known: it is sent again
        assertThat(poller.getPendingAckCount()).isEqualTo(1);

        assertThat(poller.pollNow()).isZero();
        assertThat(poller.getPendingAckCount()).isZero();
        assertThat(scripted.requests().get(2).body()).contains(jti);
        assertThat(poller.getLastPollError()).isNull();
    }

    @Test
    void stopFlushesThePendingAcknowledgementsOfSeveralBatches() {
        this.poller.setInitialDelay(Duration.ofHours(1));
        this.poller.setMaxAckBatch(2);
        List<String> queued = List.of(queue("session-1"), queue("session-2"), queue("session-3"), queue("session-4"),
                queue("session-5"));
        this.afterHandling = () -> transmitter.setAvailable(false);
        assertThatIllegalStateException().isThrownBy(this.poller::pollNow);
        assertThat(this.poller.getPendingAckCount()).isEqualTo(5);
        transmitter.setAvailable(true);

        this.poller.start();
        this.poller.stop();

        assertThat(transmitter.acknowledgedSets()).containsExactlyElementsOf(queued);
        assertThat(this.poller.getPendingAckCount()).isZero();
    }

    /**
     * A transmitter that answered 429 or 503 with Retry-After is not called before that
     * time, also not by a poller that stops and has acknowledgements left: they stay
     * pending.
     */
    @Test
    void stopDoesNotFlushWhileTheTransmitterAskedToWait() {
        var claims = transmitter.setClaims("CaepSessionRevoked", opaque("session-1")).build();
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient()
            .respond(200,
                    JSONObjectUtils
                        .toJSONString(Map.of("sets", Map.of(claims.getJWTID(), transmitter.signSet(claims)))))
            .respond(429, Map.of("Retry-After", List.of("60")), "")
            .respond(200, "{\"sets\": {}}");
        SsfPoller poller = poller(() -> URI.create(transmitter.pollUri()), () -> "token", scripted,
                new JdkSsfHttpClient());
        poller.setInitialDelay(Duration.ofHours(1));
        // the SET is handled, and the request that acknowledges it is answered with 429
        assertThatIllegalStateException().isThrownBy(poller::pollNow).withMessageContaining("429");
        assertThat(this.handled).containsExactly(claims.getJWTID());
        assertThat(scripted.requests()).hasSize(2);
        assertThat(poller.getPendingAckCount()).isEqualTo(1);

        poller.start();
        poller.stop();

        assertThat(scripted.requests()).hasSize(2);
        assertThat(poller.getPendingAckCount()).isEqualTo(1);
    }

    /**
     * The flush on stop is best effort: a store that cannot be asked, a database that is
     * gone during shutdown, must not keep the poller, and what is stopped after it, from
     * stopping.
     */
    @Test
    void stopDoesNotFailWhenTheAckStoreDoes() {
        this.poller.setInitialDelay(Duration.ofHours(1));
        this.poller.setAckStore(new InMemorySsfPollAckStore() {

            @Override
            public int size(String key) {
                throw new IllegalStateException("database is shutting down");
            }

        });
        this.poller.start();
        assertThatCode(this.poller::stop).doesNotThrowAnyException();
        assertThat(pollerThreads()).isEmpty();

        this.poller.setAckStore(new InMemorySsfPollAckStore() {

            @Override
            public List<SsfPendingAck> pending(String key, int limit) {
                throw new IllegalStateException("database is shutting down");
            }

            @Override
            public int size(String key) {
                return 1;
            }

        });
        this.poller.start();
        assertThatCode(this.poller::stop).doesNotThrowAnyException();
    }

    /**
     * A request of the flush on stop does not wait longer for its response than the time
     * the flush has left, where the HTTP client takes a timeout per request.
     */
    @Test
    void requestsOfTheFlushOnStopAreGivenTheTimeTheFlushHasLeft() {
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient();
        SsfPoller poller = poller(() -> URI.create(transmitter.pollUri()), () -> "token", scripted);
        poller.setInitialDelay(Duration.ofHours(1));
        poller.setMaxAckBatch(1);
        InMemorySsfPollAckStore store = new InMemorySsfPollAckStore();
        poller.setAckStore(store);
        poller.setTransmitter(transmitter.issuer());
        store.record(transmitter.issuer(), SsfPendingAck.ack("jti-1"));
        store.record(transmitter.issuer(), SsfPendingAck.ack("jti-2"));
        scripted.respond(200, "{\"sets\": {}}").respond(200, "{\"sets\": {}}");

        poller.start();
        poller.stop();

        assertThat(scripted.requests()).hasSize(2);
        assertThat(scripted.requests()).allSatisfy((request) -> assertThat(request.timeout()).isNotNull()
            .isPositive()
            .isLessThanOrEqualTo(Duration.ofSeconds(5)));
        assertThat(scripted.requests().get(1).timeout()).isLessThanOrEqualTo(scripted.requests().get(0).timeout());
        // a poll is not given one: the timeout of the client applies
        scripted.respond(200, "{\"sets\": {}}");
        poller.pollNow();
        assertThat(scripted.requests().get(2).timeout()).isNull();
    }

    @Test
    void stopGivesUpFlushingWhenTheTransmitterDoesNotTakeTheAcknowledgements() {
        ScriptedSsfHttpClient scripted = new ScriptedSsfHttpClient();
        SsfPoller poller = poller(() -> URI.create(transmitter.pollUri()), () -> "token", scripted);
        poller.setInitialDelay(Duration.ofHours(1));
        poller.setMaxAckBatch(1);
        InMemorySsfPollAckStore store = new InMemorySsfPollAckStore();
        poller.setAckStore(store);
        poller.setTransmitter(transmitter.issuer());
        store.record(transmitter.issuer(), SsfPendingAck.ack("jti-1"));
        store.record(transmitter.issuer(), SsfPendingAck.ack("jti-2"));
        store.record(transmitter.issuer(), SsfPendingAck.ack("jti-3"));
        // takes the first batch and fails on the second
        scripted.respond(200, "{\"sets\": {}}").respond(503, "");

        poller.start();
        poller.stop();

        assertThat(scripted.requests()).hasSize(2);
        assertThat(poller.getPendingAckCount()).isEqualTo(2);
    }

    @Test
    void acknowledgementsWaitInTheStoreUntilARequestCarriedThem() {
        InMemorySsfPollAckStore store = new InMemorySsfPollAckStore();
        this.poller.setAckStore(store);
        this.poller.setTransmitter(transmitter.issuer());
        String jti = queue("session-1");
        transmitter.queueSet("broken", "not-a-set");
        // the transmitter goes away between handling the SETs and the request that
        // acknowledges them
        this.afterHandling = () -> transmitter.setAvailable(false);

        assertThatIllegalStateException().isThrownBy(this.poller::pollNow).withMessageContaining("503");

        assertThat(this.handled).containsExactly(jti);
        assertThat(transmitter.acknowledgedSets()).isEmpty();
        assertThat(store.pending(transmitter.issuer(), 10)).extracting(SsfPendingAck::jti)
            .containsExactly(jti, "broken");
        assertThat(this.poller.getPendingAckCount()).isEqualTo(2);

        transmitter.setAvailable(true);
        this.afterHandling = () -> {
        };
        this.poller.pollNow();
        assertThat(transmitter.acknowledgedSets()).containsExactly(jti);
        assertThat(transmitter.reportedErrors()).containsOnlyKeys("broken");
        assertThat(store.size(transmitter.issuer())).isZero();
    }

    @Test
    void acknowledgementsAreSentInBatches() {
        this.poller.setMaxAckBatch(2);
        List<String> queued = List.of(queue("session-1"), queue("session-2"), queue("session-3"));

        assertThat(this.poller.pollNow()).isEqualTo(3);
        // the request after handling carried two, the third waits for the next poll
        assertThat(transmitter.acknowledgedSets()).containsExactly(queued.get(0), queued.get(1));
        assertThat(this.poller.getPendingAckCount()).isEqualTo(1);

        this.poller.pollNow();
        assertThat(transmitter.acknowledgedSets()).containsExactlyElementsOf(queued);
        assertThat(this.poller.getPendingAckCount()).isZero();
    }

    @Test
    void pendingAcknowledgementsAreAGauge() {
        this.poller.setTransmitter(transmitter.issuer());
        this.poller.setInitialDelay(Duration.ofHours(1));
        this.poller.start();
        this.poller.stop();
        assertThat(this.meterRegistry.get("easyssf.receiver.poll.pending-acks")
            .tag("transmitter", transmitter.issuer())
            .gauge()
            .value()).isZero();
        // Micrometer refers to what a gauge reads weakly: it must survive a collection
        // as long as the poller does, or it reads NaN (seen on the JDK 27 job of the CI)
        collectGarbage();
        String jti = queue("session-1");
        this.afterHandling = () -> transmitter.setAvailable(false);
        assertThatIllegalStateException().isThrownBy(this.poller::pollNow);
        assertThat(this.handled).containsExactly(jti);
        assertThat(this.meterRegistry.get("easyssf.receiver.poll.pending-acks").gauge().value()).isEqualTo(1);
    }

    @Test
    void stopFlushesThePendingAcknowledgements() {
        this.poller.setInitialDelay(Duration.ofHours(1));
        String jti = queue("session-1");
        this.afterHandling = () -> transmitter.setAvailable(false);
        assertThatIllegalStateException().isThrownBy(this.poller::pollNow);
        assertThat(this.poller.getPendingAckCount()).isEqualTo(1);
        transmitter.setAvailable(true);

        this.poller.start();
        this.poller.stop();

        assertThat(transmitter.acknowledgedSets()).containsExactly(jti);
        assertThat(this.poller.getPendingAckCount()).isZero();
    }

    @Test
    void longPollIsHeldUntilASetArrives() throws Exception {
        transmitter.setLongPollHold(Duration.ofSeconds(5));
        this.poller.setLongPolling(Duration.ofSeconds(5));
        this.poller.setInterval(Duration.ofSeconds(30));
        this.poller.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.pollRequests() >= 1);
        assertThat(transmitter.lastPollRequest()).containsEntry("returnImmediately", false);
        assertThat(this.handled).isEmpty();

        long queuedAt = System.nanoTime();
        String jti = queue("session-1");
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(this.handled).containsExactly(jti));
        // handled while the request was held, long before the hold time elapsed
        assertThat(Duration.ofNanos(System.nanoTime() - queuedAt)).isLessThan(Duration.ofSeconds(3));
        // the next request went out right away and carries the acknowledgement
        await().atMost(Duration.ofSeconds(3))
            .untilAsserted(() -> assertThat(transmitter.acknowledgedSets()).containsExactly(jti));
        assertThat(transmitter.lastPollRequest()).containsEntry("returnImmediately", false);
        this.poller.stop();
    }

    @Test
    void longPollAgainstATransmitterThatAnswersAtOnceWaitsTheInterval() {
        // the test transmitter does not hold by default
        this.poller.setLongPolling(Duration.ofSeconds(5));
        this.poller.setInterval(Duration.ofMinutes(5));
        this.poller.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.pollRequests() >= 1);
        await().during(Duration.ofSeconds(1))
            .atMost(Duration.ofSeconds(2))
            .untilAsserted(() -> assertThat(transmitter.pollRequests()).isEqualTo(1));
        this.poller.stop();
    }

    @Test
    void longPollWaitsTheIntervalWhenNoSetCouldBeSettled() {
        // the transmitter returns a SET that was not acknowledged at once: without a
        // pause the failing handler and the transmitter are called back to back
        queue("session-1");
        for (int i = 0; i < 1000; i++) {
            this.failures.add(new IllegalStateException("store is down"));
        }
        this.poller.setLongPolling(Duration.ofSeconds(5));
        this.poller.setInterval(Duration.ofMinutes(5));
        this.poller.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.pollRequests() >= 1);
        await().during(Duration.ofSeconds(1))
            .atMost(Duration.ofSeconds(2))
            .untilAsserted(() -> assertThat(transmitter.pollRequests()).isEqualTo(1));
        this.poller.stop();
        assertThat(this.handled).isEmpty();
    }

    @Test
    void setTheAckStoreFailsOnDoesNotKeepTheOthersFromBeingHandled() {
        String poison = queue("session-1");
        String fine = queue("session-2");
        this.poller.setAckStore(new InMemorySsfPollAckStore() {

            @Override
            public void record(String key, SsfPendingAck ack) {
                if (ack.jti().equals(poison)) {
                    throw new IllegalStateException("value too long for column JTI");
                }
                super.record(key, ack);
            }

        });
        assertThat(this.poller.pollNow()).isGreaterThanOrEqualTo(2);
        assertThat(this.handled).contains(fine);
        assertThat(transmitter.acknowledgedSets()).containsExactly(fine);
    }

    @Test
    void pollDoesNotAskForMoreWhenTheHandlerFailsOnEverySetOfAResponse() {
        queue("session-1");
        queue("session-2");
        for (int i = 0; i < 1000; i++) {
            this.failures.add(new IllegalStateException("store is down"));
        }
        this.poller.setMaxEvents(1);
        assertThat(this.poller.pollNow()).isEqualTo(1);
        // the transmitter said that there is more, and would have returned the same SET
        // for 100 requests in a row
        assertThat(transmitter.pollRequests()).isEqualTo(1);
        // the handler recovers: the backlog is fetched in one poll, request after request
        this.failures.clear();
        assertThat(this.poller.pollNow()).isEqualTo(2);
        assertThat(this.handled).hasSize(2);
    }

    /**
     * An acknowledgement store that, like the JDBC store with its column of 255
     * characters, cannot keep a longer {@code jti}, nor one that is not Unicode, nor,
     * like PostgreSQL, one with U+0000.
     */
    private static InMemorySsfPollAckStore storeWithAColumnForTheJti() {
        return new InMemorySsfPollAckStore() {

            @Override
            public void record(String key, SsfPendingAck ack) {
                if (ack.jti().length() > 255) {
                    throw new IllegalStateException("value too long for column JTI");
                }
                if (!SsfUnicode.isWellFormed(ack.jti())) {
                    throw new IllegalStateException("invalid byte sequence for encoding UTF8");
                }
                if (ack.jti().indexOf('\0') >= 0) {
                    throw new IllegalStateException("invalid byte sequence for encoding \"UTF8\": 0x00");
                }
                String description = ack.errorDescription();
                if (description != null && (description.indexOf('\0') >= 0 || !SsfUnicode.isWellFormed(description))) {
                    throw new IllegalStateException("invalid byte sequence for encoding \"UTF8\" in the description");
                }
                super.record(key, ack);
            }

        };
    }

    private String queueWithJti(String jti) {
        transmitter
            .queueSet(transmitter.signSet(transmitter.setClaims("CaepSessionRevoked", opaque("s")).jwtID(jti).build()));
        return jti;
    }

    @Test
    void setWithAJtiTheAckStoreCannotKeepIsReportedAndNotDeliveredAgain() {
        this.poller.setAckStore(storeWithAColumnForTheJti());
        String oversized = queueWithJti("j".repeat(256));
        // a SET listed under a key that is not its jti is reported under that key, which
        // is as long as the transmitter likes
        String oversizedKey = "k".repeat(300);
        transmitter.queueSet(oversizedKey,
                transmitter.signSet(transmitter.setClaims("CaepSessionRevoked", opaque("session-0")).build()));
        String fine = queue("session-1");

        assertThat(this.poller.pollNow()).isEqualTo(3);

        assertThat(this.handled).containsExactly(fine);
        assertThat(transmitter.acknowledgedSets()).containsExactly(fine);
        assertThat(transmitter.reportedErrors()).containsOnlyKeys(oversized, oversizedKey);
        assertThat(transmitter.reportedErrors().get(oversized)).asString().contains("invalid_request");
        assertThat(this.poller.getLastPollError()).isNull();
        assertThat(this.poller.getPendingAckCount()).isZero();
        // nothing is delivered again
        assertThat(this.poller.pollNow()).isZero();
    }

    @Test
    void setWithAJtiThatIsNotUnicodeIsReportedUnderThatJtiAndNotDeliveredAgain() {
        this.poller.setAckStore(storeWithAColumnForTheJti());
        // an escaped surrogate without its pair (RFC 8259, section 8.2): encoded as
        // UTF-8 it would go back as another jti, and the SET would come again
        String claims = transmitter.setClaims("CaepSessionRevoked", opaque("session-0"))
            .jwtID("PLACEHOLDER")
            .build()
            .toString()
            .replace("PLACEHOLDER", "\\uD800");
        transmitter.queueSet(transmitter.signSet(claims));
        String fine = queue("session-1");

        assertThat(this.poller.pollNow()).isEqualTo(2);

        assertThat(this.handled).containsExactly(fine);
        assertThat(transmitter.acknowledgedSets()).containsExactly(fine);
        assertThat(transmitter.reportedErrors()).containsOnlyKeys("\uD800");
        assertThat(transmitter.reportedErrors().get("\uD800")).asString().contains("invalid_request");
        assertThat(this.poller.getLastPollError()).isNull();
        assertThat(this.poller.pollNow()).isZero();
    }

    @Test
    void reportOfASetListedUnderAnotherJtiDoesNotCarryWhatAStoreCannotKeep() {
        this.poller.setAckStore(storeWithAColumnForTheJti());
        // the key is fine, so the report goes to the store, and its description names
        // the jti of the SET, which holds U+0000 or is not Unicode
        transmitter.queueSet("listed-1", transmitter
            .signSet(transmitter.setClaims("CaepSessionRevoked", opaque("s")).jwtID("order-\u0000-1").build()));
        transmitter.queueSet("listed-2",
                transmitter.signSet(transmitter.setClaims("CaepSessionRevoked", opaque("s"))
                    .jwtID("PLACEHOLDER")
                    .build()
                    .toString()
                    .replace("PLACEHOLDER", "order-\\uD800-2")));
        String fine = queue("session-1");

        assertThat(this.poller.pollNow()).isEqualTo(3);

        assertThat(this.handled).containsExactly(fine);
        assertThat(transmitter.acknowledgedSets()).containsExactly(fine);
        assertThat(transmitter.reportedErrors()).containsOnlyKeys("listed-1", "listed-2");
        assertThat(transmitter.reportedErrors().get("listed-1")).asString()
            .contains("invalid_request", "order-\uFFFD-1", "listed-1")
            .doesNotContain("\u0000");
        assertThat(transmitter.reportedErrors().get("listed-2")).asString().contains("order-\uFFFD-2");
        assertThat(this.poller.getLastPollError()).isNull();
        assertThat(this.poller.getPendingAckCount()).isZero();
        assertThat(this.poller.pollNow()).isZero();
    }

    @Test
    void setWithAJtiThatHoldsNulIsReportedAndNotDeliveredAgain() {
        this.poller.setAckStore(storeWithAColumnForTheJti());
        // Unicode, and written as \u0000 in JSON, but PostgreSQL keeps it in no text
        // column: the SET could not be remembered as processed
        String nul = queueWithJti("order-\u0000-1");
        String fine = queue("session-1");

        assertThat(this.poller.pollNow()).isEqualTo(2);

        assertThat(this.handled).containsExactly(fine);
        assertThat(transmitter.acknowledgedSets()).containsExactly(fine);
        assertThat(transmitter.reportedErrors()).containsOnlyKeys(nul);
        assertThat(transmitter.reportedErrors().get(nul)).asString().contains("invalid_request");
        assertThat(this.poller.getLastPollError()).isNull();
        assertThat(this.poller.getPendingAckCount()).isZero();
        assertThat(this.poller.pollNow()).isZero();
    }

    @Test
    void reportThePollerKeepsItselfIsNotSentToAnotherEndpoint() {
        try (TestTransmitter other = new TestTransmitter()) {
            AtomicReference<URI> endpoint = new AtomicReference<>(URI.create(transmitter.pollUri()));
            SsfPoller poller = poller(endpoint::get, TestTransmitter.ACCESS_TOKEN);
            poller.setAckStore(storeWithAColumnForTheJti());
            String oversized = queueWithJti("j".repeat(256));
            String fine = queue("session-1");
            // the SETs are handled, the request that acknowledges them fails
            this.afterHandling = () -> transmitter.setAvailable(false);
            assertThatIllegalStateException().isThrownBy(poller::pollNow);
            assertThat(poller.getPendingAckCount()).isEqualTo(2);
            this.afterHandling = () -> {
            };

            // the endpoint changes: what waits for the first transmitter is not for the
            // second one, neither what is in the store nor what the poller keeps itself
            endpoint.set(URI.create(other.pollUri()));
            assertThat(poller.getPendingAckCount()).isZero();
            assertThat(poller.pollNow()).isZero();
            assertThat(other.pollRequests()).isEqualTo(1);
            assertThat(other.lastPollRequest()).doesNotContainKeys("ack", "setErrs");
            assertThat(other.reportedErrors()).isEmpty();

            // and it still waits for the first one
            transmitter.setAvailable(true);
            endpoint.set(URI.create(transmitter.pollUri()));
            assertThat(poller.getPendingAckCount()).isEqualTo(2);
            assertThat(poller.pollNow()).isZero();
            assertThat(transmitter.reportedErrors()).containsOnlyKeys(oversized);
            assertThat(transmitter.acknowledgedSets()).containsExactly(fine);
            assertThat(poller.getPendingAckCount()).isZero();
        }
    }

    @Test
    void reportsThePollerKeepsItselfAreBoundedForAllEndpointsTogetherAndTheOnePolledNowGoesFirst() {
        try (TestTransmitter other = new TestTransmitter()) {
            AtomicReference<URI> endpoint = new AtomicReference<>(URI.create(transmitter.pollUri()));
            SsfPoller poller = poller(endpoint::get, TestTransmitter.ACCESS_TOKEN);
            poller.setAckStore(storeWithAColumnForTheJti());
            poller.setMaxEvents(200);
            List<String> oversized = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                oversized.add(queueWithJti("j".repeat(256) + i));
            }
            queue("session-1");
            this.afterHandling = () -> transmitter.setAvailable(false);
            assertThatIllegalStateException().isThrownBy(poller::pollNow);
            // 100 reports the poller keeps itself and an acknowledgement in the store
            assertThat(poller.getPendingAckCount()).isEqualTo(101);
            this.afterHandling = () -> {
            };

            // a SET of the other endpoint whose report the store cannot keep either: it
            // is not issued by the transmitter the poller verifies for, and it takes the
            // place of the oldest report that waits for the first endpoint
            endpoint.set(URI.create(other.pollUri()));
            String strange = "s".repeat(256);
            other.queueSet(
                    other.signSet(other.setClaims("CaepSessionRevoked", opaque("session-2")).jwtID(strange).build()));
            assertThat(poller.pollNow()).isEqualTo(1);
            assertThat(other.reportedErrors()).containsOnlyKeys(strange);

            // the first endpoint gets the 99 that are left, and delivers the SET whose
            // report made room again, which is reported then
            transmitter.setAvailable(true);
            endpoint.set(URI.create(transmitter.pollUri()));
            assertThat(poller.getPendingAckCount()).isEqualTo(100);
            assertThat(poller.pollNow()).isEqualTo(1);
            assertThat(transmitter.reportedErrors()).containsOnlyKeys(oversized.toArray(String[]::new));
            assertThat(poller.pollNow()).isZero();
        }
    }

    @Test
    void setWithAJtiTooLongToReportIsNotSettledAndDoesNotMakeALongPollSpin() {
        transmitter.setLongPollHold(Duration.ofMillis(10));
        this.poller.setAckStore(storeWithAColumnForTheJti());
        this.poller.setLongPolling(Duration.ofSeconds(5));
        this.poller.setInterval(Duration.ofHours(1));
        String endless = queueWithJti("j".repeat(8193));
        this.poller.start();
        try {
            await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.pollRequests() >= 1);
            // not reported, so the transmitter returns it at once with every request:
            // the poller waits its interval instead of asking again right away
            await().during(Duration.ofMillis(500))
                .atMost(Duration.ofSeconds(2))
                .until(() -> transmitter.pollRequests() == 1);
            assertThat(transmitter.reportedErrors()).doesNotContainKey(endless);
            assertThat(this.poller.getPendingAckCount()).isZero();
        }
        finally {
            this.poller.stop();
        }
    }

    @Test
    void reportsThePollerKeepsItselfAreBoundedAndTheRestIsReportedLater() {
        this.poller.setAckStore(storeWithAColumnForTheJti());
        this.poller.setMaxEvents(200);
        List<String> oversized = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            oversized.add(queueWithJti("j".repeat(256) + i));
        }
        // one response with all of them: 100 reports are kept and sent, the SET beyond is
        // neither reported nor settled
        assertThat(this.poller.pollNow()).isEqualTo(101);
        assertThat(transmitter.reportedErrors()).hasSize(100)
            .containsKeys(oversized.subList(0, 100).toArray(String[]::new));
        assertThat(this.poller.getPendingAckCount()).isZero();
        // it comes back with the next poll and is reported then
        assertThat(this.poller.pollNow()).isEqualTo(1);
        assertThat(transmitter.reportedErrors()).hasSize(101);
        assertThat(this.poller.pollNow()).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void reportsThePollerKeepsItselfCountForTheAckBatchAndGoFirst() {
        this.poller.setAckStore(storeWithAColumnForTheJti());
        this.poller.setMaxAckBatch(2);
        String first = queueWithJti("a".repeat(256));
        String second = queueWithJti("b".repeat(256));
        String fine1 = queue("session-1");
        String fine2 = queue("session-2");

        assertThat(this.poller.pollNow()).isEqualTo(4);
        // the one request that acknowledges right away carries a batch: the two reports
        // a restart would lose
        assertThat((Map<String, Object>) transmitter.lastPollRequest().get("setErrs")).containsOnlyKeys(first, second);
        assertThat(transmitter.lastPollRequest()).doesNotContainKey("ack");
        assertThat(transmitter.acknowledgedSets()).isEmpty();
        assertThat(this.poller.getPendingAckCount()).isEqualTo(2);

        assertThat(this.poller.pollNow()).isZero();
        assertThat(transmitter.acknowledgedSets()).containsExactlyInAnyOrder(fine1, fine2);
        assertThat(this.poller.getPendingAckCount()).isZero();
    }

    @Test
    void stopSendsTheReportsThePollerKeepsItself() {
        this.poller.setAckStore(storeWithAColumnForTheJti());
        this.poller.setMaxAckBatch(1);
        String first = queueWithJti("a".repeat(256));
        String second = queueWithJti("b".repeat(256));
        // a poll acknowledges right away with one request, which carries one batch
        assertThat(this.poller.pollNow()).isEqualTo(2);
        assertThat(transmitter.reportedErrors()).containsOnlyKeys(first);
        assertThat(this.poller.getPendingAckCount()).isEqualTo(1);

        this.poller.setInitialDelay(Duration.ofHours(1));
        this.poller.start();
        this.poller.stop();
        assertThat(transmitter.reportedErrors()).containsOnlyKeys(first, second);
        assertThat(this.poller.getPendingAckCount()).isZero();
    }

    @Test
    void stopInterruptsAHeldLongPoll() {
        transmitter.setLongPollHold(Duration.ofSeconds(30));
        this.poller.setLongPolling(Duration.ofSeconds(30));
        this.poller.start();
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.pollRequests() >= 1);
        long stoppedAt = System.nanoTime();
        this.poller.stop();
        assertThat(Duration.ofNanos(System.nanoTime() - stoppedAt)).isLessThan(Duration.ofSeconds(5));
        assertThat(this.poller.isRunning()).isFalse();
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(pollerThreads()).isEmpty());
    }

    @Test
    void pollNowAsksForAnImmediateAnswerEvenWhenLongPolling() {
        transmitter.setLongPollHold(Duration.ofSeconds(30));
        this.poller.setLongPolling(Duration.ofSeconds(30));
        long started = System.nanoTime();
        assertThat(this.poller.pollNow()).isZero();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        assertThat(transmitter.lastPollRequest()).containsEntry("returnImmediately", true);
    }

    /**
     * Runs a garbage collection that clears weak references, provably:
     * {@code System.gc()} is only a hint, so this allocates and asks until a weak
     * reference of its own is cleared, and fails rather than letting a test pass without
     * the collection.
     */
    private static void collectGarbage() {
        WeakReference<Object> sentinel = new WeakReference<>(new Object());
        List<byte[]> garbage = new ArrayList<>();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            // small arrays, as G1 allocates large ones outside the young generation
            for (int i = 0; i < 256; i++) {
                garbage.add(new byte[64 * 1024]);
            }
            garbage.clear();
            System.gc();
            assertThat(sentinel.get()).as("no garbage collection could be provoked").isNull();
        });
    }

    private String queue(String sessionId) {
        var claims = transmitter.setClaims("CaepSessionRevoked", opaque(sessionId)).build();
        transmitter.queueSet(transmitter.signSet(claims));
        return claims.getJWTID();
    }

    private double counter(String name, String... tags) {
        return this.meterRegistry.get(name).tags(tags).counter().count();
    }

}
