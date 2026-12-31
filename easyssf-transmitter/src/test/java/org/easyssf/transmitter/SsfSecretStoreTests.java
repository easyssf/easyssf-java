package org.easyssf.transmitter;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.transmitter.contract.TestClock;
import org.easyssf.transmitter.outbox.InMemorySsfOutboxStore;
import org.easyssf.transmitter.outbox.SsfOutboxBackoff;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfSecretStore;
import org.easyssf.transmitter.stream.SsfTransmitterException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The header a receiver wants on its pushes is kept where the application keeps secrets,
 * and the stream with what stands for it.
 */
class SsfSecretStoreTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    /**
     * Keeps secrets by the stream they are for, as a vault would by a path, and notes
     * what it was asked.
     */
    private static final class Vault implements SsfSecretStore {

        private final Map<String, String> secrets = new ConcurrentHashMap<>();

        private final List<String> asked = new ArrayList<>();

        private volatile boolean away;

        @Override
        public String store(Context context, String secret) {
            String reference = "vault:" + context.receiver() + "/" + context.streamId();
            this.asked.add("store " + context.receiver());
            this.secrets.put(reference, secret);
            return reference;
        }

        @Override
        public String resolve(Context context, String reference) {
            if (this.away) {
                throw new IllegalStateException("the vault is away: https://vault.example/v1/secret?token=v4ult");
            }
            assertThat(reference).isEqualTo("vault:" + context.receiver() + "/" + context.streamId());
            return this.secrets.get(reference);
        }

        @Override
        public void delete(Context context, String reference) {
            this.asked.add("delete " + context.receiver());
            this.secrets.remove(reference);
        }

    }

    private final Vault vault = new Vault();

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    private final TestClock clock = new TestClock();

    private final InMemorySsfStreamStore streams = new InMemorySsfStreamStore();

    private final InMemorySsfOutboxStore outbox = new InMemorySsfOutboxStore(this.clock);

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
        .streamStore(this.streams)
        .outboxStore(this.outbox)
        .secretStore(this.vault)
        .clock(this.clock)
        .pusher(this.pusher)
        .pushExecutor(Runnable::run)
        .build();

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    private SsfStreamConfiguration createStream(String receiver, String authorizationHeader) {
        return this.transmitter.streamManagementService()
            .createStream(receiver,
                    SsfStreamRequest.push(ENDPOINT, authorizationHeader, List.of("CaepSessionRevoked"), null));
    }

    private SsfEventStream stored(SsfStreamConfiguration stream) {
        return this.streams.find(ISSUER, stream.streamId()).orElseThrow();
    }

    private void publish() {
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
    }

    @Test
    void streamIsKeptWithWhatStandsForItsHeader() {
        SsfStreamConfiguration stream = createStream("acme", "Bearer s3cret");
        String reference = "vault:acme/" + stream.streamId();
        SsfEventStream stored = stored(stream);
        assertThat(stored.pushAuthorizationHeader()).isEqualTo(reference);
        // neither in what the receiver asked for nor in what the stream is
        assertThat(stored.request().claims().toString()).doesNotContain("s3cret");
        assertThat(stored.configuration().claims().toString()).doesNotContain("s3cret").doesNotContain(reference);
        assertThat(this.vault.secrets).containsOnly(Map.entry(reference, "Bearer s3cret"));
    }

    @Test
    void nothingIsPushedWithoutTheHeaderWhenItCannotBeHad() {
        createStream("acme", "Bearer s3cret");
        this.vault.away = true;
        publish();
        assertThat(this.pusher.pushes).isEmpty();
        SsfOutboxEntry waiting = this.transmitter.outboxAdministration()
            .entries(SsfOutboxKinds.PUSH, SsfOutboxStatus.PENDING, 10)
            .get(0);
        assertThat(waiting.attempts()).isEqualTo(1);
        // by its type: what a secret store throws may name where it keeps the secrets
        assertThat(waiting.lastError())
            .isEqualTo("the authorization of the push could not be had: java.lang.IllegalStateException");

        // tried again like a push that failed
        this.vault.away = false;
        this.clock.advance(SsfOutboxBackoff.DEFAULT.delayAfter(1));
        publish();
        assertThat(this.pusher.pushes).hasSize(2)
            .allMatch((push) -> "Bearer s3cret".equals(push.authorizationHeader()));
    }

    @Test
    void pushCarriesTheHeaderAndNobodyReadsIt() {
        SsfStreamConfiguration stream = createStream("acme", "Bearer s3cret");
        // the header is the receiver's secret: not in what it reads, nor what stands
        // for it
        assertThat(stream.delivery().authorizationHeader()).isNull();
        assertThat(this.transmitter.streamReaderService().getStream("acme", stream.streamId())).isEqualTo(stream);
        assertThat(this.transmitter.streamReaderService().getStreams("acme").toString()).doesNotContain("vault:");

        publish();
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(this.pusher.pushes.get(0).authorizationHeader()).isEqualTo("Bearer s3cret");
    }

    @Test
    void streamWithoutAHeaderAsksForNoSecret() {
        SsfStreamConfiguration stream = createStream("acme", null);
        publish();
        assertThat(this.pusher.pushes.get(0).authorizationHeader()).isNull();
        this.transmitter.streamManagementService().deleteStream("acme", stream.streamId());
        assertThat(this.vault.asked).isEmpty();
    }

    @Test
    void changedHeaderIsPutAwayAndAChangeOfSomethingElseLeavesItAlone() {
        SsfStreamConfiguration stream = createStream("acme", "Bearer s3cret");
        // the description only: the delivery is kept as it is stored
        this.transmitter.streamManagementService()
            .updateStream("acme", stream.streamId(), SsfStreamRequest.builder().description("ours").build());
        assertThat(stored(stream).pushAuthorizationHeader()).isEqualTo("vault:acme/" + stream.streamId());
        assertThat(this.vault.asked).containsExactly("store acme");

        this.transmitter.streamManagementService()
            .updateStream("acme", stream.streamId(),
                    SsfStreamRequest.builder()
                        .delivery(SsfStreamDelivery.push(ENDPOINT).withAuthorizationHeader("Bearer other"))
                        .build());
        assertThat(stored(stream).request().claims().toString()).doesNotContain("Bearer other");
        // written to the same place: nothing to remove
        assertThat(this.vault.asked).containsExactly("store acme", "store acme");
        assertThat(this.vault.secrets).containsOnly(Map.entry("vault:acme/" + stream.streamId(), "Bearer other"));
        publish();
        assertThat(this.pusher.pushes.get(0).authorizationHeader()).isEqualTo("Bearer other");
    }

    @Test
    void secretIsRemovedWithItsHeaderAndWithItsStream() {
        SsfStreamConfiguration stream = createStream("acme", "Bearer s3cret");
        // pushed to without a header from now on
        this.transmitter.streamManagementService()
            .replaceStream("acme", stream.streamId(),
                    SsfStreamRequest.push(ENDPOINT, null, List.of("CaepSessionRevoked"), null));
        assertThat(stored(stream).pushAuthorizationHeader()).isNull();
        assertThat(this.vault.secrets).isEmpty();
        assertThat(this.vault.asked).containsExactly("store acme", "delete acme");

        SsfStreamConfiguration other = createStream("globex", "Bearer theirs");
        assertThat(this.vault.secrets).hasSize(1);
        this.transmitter.streamManagementService().deleteStream("globex", other.streamId());
        assertThat(this.vault.secrets).isEmpty();
    }

    @Test
    void streamThatIsRefusedLeavesNoSecret() {
        createStream("acme", "Bearer s3cret");
        // a receiver has one stream that is pushed to
        assertThatExceptionOfType(SsfTransmitterException.class).isThrownBy(() -> createStream("acme", "Bearer two"));
        assertThat(this.vault.secrets).hasSize(1).containsValue("Bearer s3cret");
        assertThat(this.vault.asked).containsExactly("store acme", "store acme", "delete acme");
    }

    @Test
    void headerStaysWithTheStreamUnlessTheApplicationKeepsSecretsElsewhere() {
        try (SsfTransmitter plain = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build()) {
            SsfStreamConfiguration stream = plain.streamManagementService()
                .createStream("acme",
                        SsfStreamRequest.push(ENDPOINT, "Bearer s3cret", List.of("CaepSessionRevoked"), null));
            assertThat(plain.streamReaderService().getEventStream("acme", stream.streamId()).pushAuthorizationHeader())
                .isEqualTo("Bearer s3cret");
            plain.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            assertThat(this.pusher.pushes.get(0).authorizationHeader()).isEqualTo("Bearer s3cret");
        }
    }

}
