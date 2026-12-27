package org.easyssf.transmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.transmitter.auth.SsfAccessDeniedException;
import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.auth.SsfTransmitterOperation;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * What the application operates a transmitter with asks its authorizer first.
 */
class SsfTransmitterAuthorizerTests {

    private static final String ISSUER = "https://transmitter.example";

    /**
     * What the caller may do; everything else is refused.
     */
    private final Set<SsfTransmitterOperation> allowed = new java.util.HashSet<>();

    /**
     * What was asked: the operation, the receiver and whether a stream was named.
     */
    private final List<String> asked = new ArrayList<>();

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
        .authorizer((operation, context) -> {
            assertThat(context.issuer()).isEqualTo(ISSUER);
            this.asked.add(operation.value() + " " + context.receiver() + " " + (context.streamId() != null));
            if (!this.allowed.contains(operation)) {
                throw new SsfAccessDeniedException(operation, "not allowed: " + operation.value());
            }
        })
        .build();

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    private SsfStreamConfiguration stream() {
        return this.transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
    }

    private void refused(SsfTransmitterOperation operation, Runnable call) {
        assertThatExceptionOfType(SsfAccessDeniedException.class).as(operation.value())
            .isThrownBy(call::run)
            .satisfies((ex) -> assertThat(ex.operation()).isEqualTo(operation));
    }

    @Test
    void callerThatMayNotIsRefusedEveryOperationOnStreamsAndNothingIsDone() {
        String streamId = stream().streamId();
        var streams = this.transmitter.streamAdministrationService();
        refused(SsfTransmitterOperation.STREAM_READ, streams::getEventStreams);
        refused(SsfTransmitterOperation.STREAM_READ, () -> streams.findEventStream(streamId));
        refused(SsfTransmitterOperation.STREAM_STATUS, () -> streams.updateStatus(streamId, "paused", null));
        refused(SsfTransmitterOperation.STREAM_VERIFY, () -> streams.sendVerification(streamId));
        refused(SsfTransmitterOperation.STREAM_EXPIRE, streams::expireInactiveStreams);
        refused(SsfTransmitterOperation.STREAM_DELETE, () -> streams.deleteStream(streamId));

        // the stream is as it was, and nothing was queued for it
        SsfTransmitterAuthorizer.asSystem(() -> {
            assertThat(streams.findEventStream(streamId).orElseThrow().status().status())
                .isEqualTo(SsfStreamStatus.ENABLED);
            assertThat(this.transmitter.outboxAdministration().counts(SsfOutboxKinds.POLL)).isEmpty();
        });
    }

    @Test
    void callerThatMayNotIsRefusedEveryOperationOnTheOutboxAndNothingIsDone() {
        stream();
        this.transmitter.publish("CaepSessionRevoked", SsfSubject.email("user@example.com"), null);
        var outbox = this.transmitter.outboxAdministration();
        SsfOutboxEntry entry = SsfTransmitterAuthorizer
            .asSystem(() -> outbox.entries(SsfOutboxKinds.POLL, SsfOutboxStatus.PENDING, 10).get(0));

        refused(SsfTransmitterOperation.OUTBOX_READ, () -> outbox.counts(SsfOutboxKinds.POLL));
        refused(SsfTransmitterOperation.OUTBOX_READ, () -> outbox.deadLetters(SsfOutboxKinds.POLL, 10));
        refused(SsfTransmitterOperation.OUTBOX_READ, () -> outbox.entry(entry.id()));
        refused(SsfTransmitterOperation.OUTBOX_RETRY, () -> outbox.retry(SsfOutboxKinds.POLL, List.of(entry.id())));
        refused(SsfTransmitterOperation.OUTBOX_DELETE, () -> outbox.delete(SsfOutboxKinds.POLL, List.of(entry.id())));

        SsfTransmitterAuthorizer.asSystem(() -> assertThat(outbox.entry(entry.id())).isPresent());
    }

    @Test
    void callerThatMayNotLookDoesNotLearnWhetherAStreamIsThere() {
        refused(SsfTransmitterOperation.STREAM_READ,
                () -> this.transmitter.streamAdministrationService().findEventStream("no-such-stream"));
        refused(SsfTransmitterOperation.OUTBOX_READ, () -> this.transmitter.outboxAdministration().entry("none"));
    }

    @Test
    void whatAReceiverDoesWithItsStreamAndWhatIsPublishedIsNotAsked() {
        SsfStreamConfiguration stream = stream();
        this.transmitter.publish("CaepSessionRevoked", SsfSubject.email("user@example.com"), null);
        this.transmitter.streamManagementService().deleteStream("acme", stream.streamId());
        assertThat(this.asked).isEmpty();
    }

    @Test
    void authorizerIsAskedWithTheReceiverOfTheStreamWhereThereIsOne() {
        this.allowed.addAll(Set.of(SsfTransmitterOperation.values()));
        String streamId = stream().streamId();
        var streams = this.transmitter.streamAdministrationService();
        assertThat(streams.getEventStreams()).hasSize(1);
        assertThat(streams.updateStatus(streamId, "paused", "maintenance").status()).isEqualTo(SsfStreamStatus.PAUSED);
        assertThat(streams.findEventStream("no-such-stream")).isEmpty();
        // the stream updated event of the pause
        var outbox = this.transmitter.outboxAdministration();
        SsfOutboxEntry entry = outbox.entries(SsfOutboxKinds.POLL, SsfOutboxStatus.PENDING, 10).get(0);
        assertThat(outbox.entry(entry.id())).isPresent();
        assertThat(this.asked).containsExactly("stream:read null false", "stream:status acme true",
                "stream:read null true", "outbox:read null false", "outbox:read acme true");
    }

    @Test
    void applicationItselfIsNotAskedOnItsThreadButIsOnAnother() {
        String streamId = stream().streamId();
        var streams = this.transmitter.streamAdministrationService();
        SsfTransmitterAuthorizer.asSystem(() -> {
            // also inside another call of the same kind
            SsfTransmitterAuthorizer.asSystem(() -> streams.sendVerification(streamId));
            assertThat(streams.updateStatus(streamId, "disabled", null).status()).isEqualTo(SsfStreamStatus.DISABLED);
            assertThat(CompletableFuture.supplyAsync(() -> {
                try {
                    streams.getEventStreams();
                    return "allowed";
                }
                catch (SsfAccessDeniedException ex) {
                    return "refused";
                }
            }).join()).isEqualTo("refused");
        });
        assertThat(this.asked).containsExactly("stream:read null false");
        // and is asked again afterwards
        refused(SsfTransmitterOperation.STREAM_READ, streams::getEventStreams);
    }

    @Test
    void everythingIsAllowedWithoutAnAuthorizer() {
        try (SsfTransmitter open = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .build()) {
            assertThat(open.streamAdministrationService().getEventStreams()).isEmpty();
            assertThat(open.outboxAdministration().counts(SsfOutboxKinds.PUSH)).isEmpty();
        }
    }

    @Test
    void operationIsNamedByWhatItIsAboutAndWhatItDoes() {
        assertThat(SsfTransmitterOperation.STREAM_DELETE.value()).isEqualTo("stream:delete");
        assertThat(SsfTransmitterOperation.OUTBOX_READ.resource()).isEqualTo("outbox");
        assertThat(SsfTransmitterOperation.OUTBOX_READ.isRead()).isTrue();
        assertThat(SsfTransmitterOperation.OUTBOX_RETRY.isRead()).isFalse();
    }

}
