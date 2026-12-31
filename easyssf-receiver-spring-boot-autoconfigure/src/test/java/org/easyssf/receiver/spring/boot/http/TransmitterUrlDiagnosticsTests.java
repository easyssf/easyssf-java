package org.easyssf.receiver.spring.boot.http;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.receiver.event.SsfEventHandlingException;
import org.easyssf.receiver.poll.SsfPoller;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.spring.boot.SsfTransmitterFactory;
import org.easyssf.receiver.spring.boot.SsfTransmitterProperties;
import org.easyssf.receiver.spring.boot.health.SsfReceiverHealthIndicator;
import org.easyssf.receiver.stream.SsfStreamClient;
import org.easyssf.receiver.stream.SsfStreamException;
import org.easyssf.receiver.transmitter.ClientCredentialsSsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.SsfTransmitter;
import org.easyssf.receiver.transmitter.SsfTransmitterMetadataResolver;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;
import org.easyssf.receiver.transmitter.SsfTransmitters;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.RestClient;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

@ExtendWith(OutputCaptureExtension.class)
class TransmitterUrlDiagnosticsTests {

    @Test
    void healthKeepsDiscoveredJwksCredentialsOutOfDetails() {
        String discovery = """
                {"issuer":"https://idp.example","jwks_uri":"https://idp.example/jwks?key=jwks-secret"}
                """;
        var resolver = new SsfTransmitterMetadataResolver("https://idp.example", null,
                (request) -> new SsfHttpResponse(200, Map.of(), discovery));
        assertThat(resolver.resolve().jwksUri().getQuery()).isEqualTo("key=jwks-secret");
        var transmitter = SsfTransmitter.builder("test", resolver.getIssuer())
            .metadataResolver(resolver)
            .verifier((encoded) -> {
                throw new AssertionError();
            })
            .build();
        var health = new SsfReceiverHealthIndicator(new SsfTransmitters(List.of(transmitter))).health();
        assertThat(health.getDetails().toString()).doesNotContain("jwks-secret");
    }

    @Test
    void failedTokenRequestKeepsTokenEndpointSecretsOutOfPollHealth() {
        URI token = URI.create("https://auth.example/token?key=token-secret");
        SsfHttpClient client = (request) -> new SsfHttpResponse(503, Map.of(), "");
        var provider = new ClientCredentialsSsfTransmitterTokenProvider(client, token, "client", "password");
        SsfSetProcessor processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of());
        SsfPoller poller = new SsfPoller(client, provider, () -> URI.create("https://idp.example/poll"), processor);
        assertThatIllegalStateException().isThrownBy(poller::pollNow);
        assertThat(poller.getLastPollError()).contains("Poll request failed", "status 503")
            .doesNotContain("token-secret", "idp.example/poll");
    }

    @Test
    void streamErrorQuotingTheRequestKeepsTheQueryOutOfTheMessage() {
        URI metadata = URI.create("https://idp.example/metadata");
        String discovery = """
                {"issuer":"https://idp.example","jwks_uri":"https://idp.example/jwks",
                 "configuration_endpoint":"https://idp.example/streams?key=stream-secret"}
                """;
        SsfHttpClient client = (request) -> request.uri().equals(metadata)
                ? new SsfHttpResponse(200, Map.of(), discovery) : new SsfHttpResponse(400, Map.of(), """
                        {"error":"invalid_request","error_description":"Cannot GET %s"}
                        """.formatted(request.uri()));
        SsfStreamClient streams = new SsfStreamClient(client, () -> "token",
                new SsfTransmitterMetadataResolver("https://idp.example", metadata, client));
        assertThatExceptionOfType(SsfStreamException.class).isThrownBy(streams::getStreams)
            .withMessageContaining("400")
            .withMessageNotContaining("stream-secret");
    }

    @Test
    void issuerWithUserInformationIsRefusedWithoutShowingIt(CapturedOutput output) {
        SsfTransmitterProperties properties = new SsfTransmitterProperties();
        properties.setTransmitterIssuer("https://user:issuer-secret@idp.example");
        assertThatExceptionOfType(RuntimeException.class)
            .isThrownBy(() -> SsfTransmitterFactory.metadataResolver("test", properties, (request) -> {
                throw new AssertionError();
            }))
            .withMessageContaining("must not have user information")
            .withMessageNotContaining("issuer-secret");
        assertThat(output).doesNotContain("issuer-secret");
    }

    @Test
    void metadataDebugLogDoesNotExposeTheTransportCauseCredentials(CapturedOutput output) {
        Logger logger = (Logger) LoggerFactory.getLogger(SsfTransmitterMetadataResolver.class);
        Level previous = logger.getLevel();
        try {
            logger.setLevel(Level.DEBUG);
            URI metadata = URI.create("https://idp.example/metadata?key=meta-secret");
            RestClient rest = RestClient.builder().requestInterceptor((request, body, execution) -> {
                throw new IOException("test timeout");
            }).build();
            var resolver = new SsfTransmitterMetadataResolver("https://idp.example", metadata,
                    new RestClientSsfHttpClient(rest));
            assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(resolver::resolve);
            assertThat(output).contains("Could not resolve SSF transmitter metadata").doesNotContain("meta-secret");
        }
        finally {
            logger.setLevel(previous);
        }
    }

    @Test
    void failedAckWriteKeepsThePollEndpointOutOfLogs(CapturedOutput output) {
        URI endpoint = URI.create("https://idp.example/poll?token=write-secret");
        SsfHttpClient client = (request) -> new SsfHttpResponse(200, Map.of(), "{\"sets\":{\"id\":\"bad\"}}");
        SsfSetProcessor processor = new SsfSetProcessor((encoded) -> {
            throw new org.easyssf.receiver.set.SsfSetVerificationException("invalid_request", "bad SET");
        }, null, List.of());
        SsfPoller poller = new SsfPoller(client, () -> "token", () -> endpoint, processor);
        poller.setAckStore(new org.easyssf.receiver.poll.InMemorySsfPollAckStore() {

            @Override
            public void record(String key, org.easyssf.receiver.poll.SsfPendingAck ack) {
                throw new IllegalStateException("Cannot record for " + key);
            }

        });
        assertThat(poller.pollNow()).isOne();
        assertThat(poller.getLastPollError()).contains("IllegalStateException").doesNotContain("write-secret");
        assertThat(output).doesNotContain("write-secret");
    }

    @Test
    void failedAckFlushKeepsThePollEndpointOutOfLogs(CapturedOutput output) {
        URI endpoint = URI.create("https://idp.example/poll?token=flush-secret");
        SsfSetProcessor processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of());
        SsfPoller poller = new SsfPoller((request) -> {
            throw new AssertionError();
        }, () -> "token", () -> endpoint, processor);
        poller.setInitialDelay(java.time.Duration.ofHours(1));
        poller.setAckStore(new org.easyssf.receiver.poll.InMemorySsfPollAckStore() {

            @Override
            public int size(String key) {
                throw new IllegalStateException("Cannot count for " + key);
            }

        });
        Logger logger = (Logger) LoggerFactory.getLogger(SsfPoller.class);
        Level original = logger.getLevel();
        try {
            logger.setLevel(Level.DEBUG);
            poller.start();
            poller.stop();
            assertThat(output).doesNotContain("flush-secret");
        }
        finally {
            logger.setLevel(original);
        }
    }

    @Test
    void handlerFailureKeepsTheEndpointOutOfLogs(CapturedOutput output) {
        try (SsfSetProcessor processor = new SsfSetProcessor(
                (encoded) -> new SsfEventToken(encoded, "https://idp.example", Instant.now(), List.of(),
                        Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of()), null, null, Map.of()),
                null, List.of((context) -> {
                    throw new IllegalStateException("GET https://store.example/users?token=handler-secret failed");
                }))) {
            assertThatExceptionOfType(SsfEventHandlingException.class).isThrownBy(() -> processor.process("jti-1"));
            assertThat(output).contains("failed for SET jti-1").doesNotContain("handler-secret");
        }
    }

    /**
     * A handler may throw the exception of easyssf with words of its own. They are not
     * the words of easyssf, and are not logged either.
     */
    @Test
    void handlerFailureWithAnExceptionOfEasyssfKeepsItsWordsOutOfLogs(CapturedOutput output) {
        try (SsfSetProcessor processor = new SsfSetProcessor(
                (encoded) -> new SsfEventToken(encoded, "https://idp.example", Instant.now(), List.of(),
                        Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of()), null, null, Map.of()),
                null, List.of((context) -> {
                    throw new SsfEventHandlingException("GET https://store.example/users?token=handler-secret failed",
                            null);
                }))) {
            assertThatExceptionOfType(SsfEventHandlingException.class).isThrownBy(() -> processor.process("jti-2"));
            assertThat(output).contains("failed for SET jti-2").doesNotContain("handler-secret");
        }
    }

    /**
     * A store of acknowledgements of the application may throw an exception of easyssf
     * with words of its own, which name the key it was asked under: the poll endpoint.
     */
    @Test
    void ackStoreThatThrowsAnExceptionOfEasyssfKeepsThePollEndpointOutOfTheLastError(CapturedOutput output) {
        URI endpoint = URI.create("https://idp.example/poll?token=pending-secret");
        SsfSetProcessor processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of());
        SsfPoller poller = new SsfPoller((request) -> {
            throw new AssertionError();
        }, () -> "token", () -> endpoint, processor);
        poller.setAckStore(new org.easyssf.receiver.poll.InMemorySsfPollAckStore() {

            @Override
            public List<org.easyssf.receiver.poll.SsfPendingAck> pending(String key, int limit) {
                throw new SsfTransmitterUnavailableException("Cannot read for " + key, null);
            }

        });
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(poller::pollNow);
        assertThat(poller.getLastPollError()).isEqualTo(SsfTransmitterUnavailableException.class.getName());
        assertThat(output).doesNotContain("pending-secret");
    }

    @Test
    void ackStoreThatFailsAfterASetWasHandledKeepsThePollEndpointOutOfLogs(CapturedOutput output) {
        URI endpoint = URI.create("https://idp.example/poll?token=record-secret");
        SsfHttpClient client = (request) -> new SsfHttpResponse(200, Map.of(), "{\"sets\":{\"jti-3\":\"set\"}}");
        SsfSetProcessor processor = new SsfSetProcessor((encoded) -> new SsfEventToken("jti-3", "https://idp.example",
                Instant.now(), List.of(), Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of()), null, null, Map.of()),
                null, List.of());
        SsfPoller poller = new SsfPoller(client, () -> "token", () -> endpoint, processor);
        poller.setAckStore(new org.easyssf.receiver.poll.InMemorySsfPollAckStore() {

            @Override
            public void record(String key, org.easyssf.receiver.poll.SsfPendingAck ack) {
                throw new SsfEventHandlingException("Cannot record for " + key, null);
            }

        });
        poller.pollNow();
        assertThat(poller.getLastPollError()).contains(SsfEventHandlingException.class.getName())
            .doesNotContain("record-secret");
        assertThat(output).doesNotContain("record-secret");
    }

    @Test
    void ackStoreThatThrowsAnExceptionOfEasyssfOnStopKeepsThePollEndpointOutOfLogs(CapturedOutput output) {
        URI endpoint = URI.create("https://idp.example/poll?token=size-secret");
        SsfSetProcessor processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of());
        SsfPoller poller = new SsfPoller((request) -> {
            throw new AssertionError();
        }, () -> "token", () -> endpoint, processor);
        poller.setInitialDelay(java.time.Duration.ofHours(1));
        poller.setAckStore(new org.easyssf.receiver.poll.InMemorySsfPollAckStore() {

            @Override
            public int size(String key) {
                throw new SsfTransmitterUnavailableException("Cannot count for " + key, null);
            }

        });
        Logger logger = (Logger) LoggerFactory.getLogger(SsfPoller.class);
        Level original = logger.getLevel();
        try {
            logger.setLevel(Level.DEBUG);
            poller.start();
            poller.stop();
            assertThat(output).contains("Could not acknowledge the pending SETs").doesNotContain("size-secret");
        }
        finally {
            logger.setLevel(original);
        }
    }

    @Test
    void scheduledAckReadKeepsThePollEndpointOutOfWarnings(CapturedOutput output) {
        URI endpoint = URI.create("https://idp.example/poll?token=scheduled-secret");
        try (var processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of())) {
            SsfPoller poller = new SsfPoller((request) -> {
                throw new AssertionError();
            }, () -> "token", () -> endpoint, processor);
            poller.setAckStore(new org.easyssf.receiver.poll.InMemorySsfPollAckStore() {

                @Override
                public List<org.easyssf.receiver.poll.SsfPendingAck> pending(String key, int limit) {
                    throw new SsfTransmitterUnavailableException("Cannot read for " + key, null);
                }

            });
            poller.setFlushOnStop(false);
            poller.setInterval(java.time.Duration.ofHours(1));
            try {
                poller.start();
                org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(5))
                    .until(() -> output.getAll().contains("Could not poll the SSF transmitter"));
                assertThat(poller.getLastPollError()).isEqualTo(SsfTransmitterUnavailableException.class.getName());
                assertThat(output).doesNotContain("scheduled-secret");
            }
            finally {
                poller.stop();
            }
        }
    }

    @Test
    void pollHealthExplainsARefusedEndpointWithoutQuotingIt() {
        URI endpoint = URI.create("http://idp.example/poll?token=private");
        try (var processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of())) {
            SsfPoller poller = new SsfPoller((request) -> {
                throw new AssertionError();
            }, () -> "token", () -> endpoint, processor);
            assertThatExceptionOfType(IllegalArgumentException.class).isThrownBy(poller::pollNow)
                .withMessageContaining("must use https");
            assertThat(poller.getLastPollError()).contains("must use https").doesNotContain("private");
        }
    }

    @Test
    void scheduledTokenProviderFailureKeepsItsMessageOutOfLogsAndHealth(CapturedOutput output) {
        try (var processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of())) {
            SsfPoller poller = new SsfPoller((request) -> {
                throw new AssertionError();
            }, () -> {
                throw new SsfTransmitterUnavailableException("POST https://auth.example/token?key=provider-secret",
                        null);
            }, () -> URI.create("https://idp.example/poll"), processor);
            poller.setFlushOnStop(false);
            poller.setInterval(java.time.Duration.ofHours(1));
            try {
                poller.start();
                org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(5))
                    .until(() -> output.getAll().contains("Could not poll the SSF transmitter"));
                assertThat(poller.getLastPollError()).contains("Poll request failed").doesNotContain("provider-secret");
                assertThat(output).doesNotContain("provider-secret");
            }
            finally {
                poller.stop();
            }
        }
    }

    @Test
    void refusedEndpointUsesTheSameSafeMessageOnScheduleAndRecovers(CapturedOutput output) {
        var endpoint = new java.util.concurrent.atomic.AtomicReference<>(
                URI.create("https://user:pass-secret@idp.example/poll?token=uri-secret"));
        try (var processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of())) {
            var requests = new java.util.concurrent.atomic.AtomicInteger();
            SsfPoller poller = new SsfPoller((request) -> {
                requests.incrementAndGet();
                return new SsfHttpResponse(200, Map.of(), "{\"sets\":{}}");
            }, () -> "token", endpoint::get, processor);
            poller.setFlushOnStop(false);
            poller.setInterval(java.time.Duration.ofHours(1));
            try {
                poller.start();
                org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(5))
                    .until(() -> output.getAll().contains("Could not poll the SSF transmitter"));
                assertThat(poller.getLastPollError()).isEqualTo("The poll endpoint must not have user information");
                assertThat(output).contains(poller.getLastPollError()).doesNotContain("pass-secret", "uri-secret");
            }
            finally {
                poller.stop();
            }
            endpoint.set(URI.create("https://idp.example/poll?token=uri-secret#part"));
            assertThatExceptionOfType(IllegalArgumentException.class).isThrownBy(poller::pollNow);
            assertThat(poller.getLastPollError()).isEqualTo("The poll endpoint must not have a fragment");
            assertThat(requests.get()).isZero();
            endpoint.set(URI.create("https://idp.example/poll"));
            assertThat(poller.pollNow()).isZero();
            assertThat(poller.getLastPollError()).isNull();
            assertThat(requests.get()).isEqualTo(1);
        }
    }

    @Test
    void pollResponseThatCannotBeReadIsSaidAsAPollRequestThatFailed() {
        try (var processor = new SsfSetProcessor((encoded) -> {
            throw new AssertionError();
        }, null, List.of())) {
            SsfPoller poller = new SsfPoller((request) -> new SsfHttpResponse(200, Map.of(), "[]"), () -> "token",
                    () -> URI.create("https://idp.example/poll"), processor);
            assertThatExceptionOfType(IllegalStateException.class).isThrownBy(poller::pollNow);
            assertThat(poller.getLastPollError())
                .isEqualTo("Poll request failed: the response is not a JSON object (RFC 8936, section 2.3)");
        }
    }

}
