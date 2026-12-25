package org.easyssf.transmitter;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamMetadata;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * What the transmitter keeps of a stream for itself and the application, next to what the
 * receiver sees.
 */
class SsfEventStreamTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final Instant CREATED = Instant.parse("2026-12-01T10:00:00Z");

    private final InMemorySsfStreamStore streamStore = new InMemorySsfStreamStore();

    private final AtomicReference<Instant> now = new AtomicReference<>(CREATED);

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
        .streamStore(this.streamStore)
        .clock(this.now::get)
        .build();

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    private SsfEventStream stored(SsfStreamConfiguration stream) {
        return this.streamStore.find(ISSUER, stream.streamId()).orElseThrow();
    }

    @Test
    void streamWithoutMetadataCannotBeBuilt() {
        SsfStreamRequest request = SsfStreamRequest.poll(List.of(), null);
        SsfStreamConfiguration configuration = SsfStreamConfiguration.builder(request)
            .streamId("stream-1")
            .issuer(ISSUER)
            .build();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventStream.builder("receiver").configuration(configuration).request(request).build());
    }

    @Test
    void timesAreKeptToTheSecondSoThatAnyDatabaseReturnsThemAsStored() {
        this.now.set(CREATED.plusNanos(999_999_999));
        SsfStreamConfiguration stream = this.transmitter.streamManagementService()
            .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        SsfEventStream stored = stored(stream);
        assertThat(stored.metadata().createdAt()).isEqualTo(CREATED);
        assertThat(stored.metadata().updatedAt()).isEqualTo(CREATED);

        // as a store reads it back from the seconds it kept
        SsfEventStream read = stored.toBuilder()
            .metadata(SsfStreamMetadata.of(Instant.ofEpochSecond(stored.metadata().createdAt().getEpochSecond()),
                    Instant.ofEpochSecond(stored.metadata().updatedAt().getEpochSecond()), Map.of()))
            .build();
        assertThat(read).isEqualTo(stored);
    }

    @Test
    void receiverDoesNotSeeWhatTheTransmitterNotes() {
        SsfStreamConfiguration stream = this.transmitter.streamManagementService()
            .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        SsfEventStream noted = stored(stream);
        this.streamStore
            .save(noted.toBuilder().metadata(noted.metadata().withAttribute("approved-by", "admin")).build());

        Map<String, Object> seen = this.transmitter.streamReaderService()
            .getStream("receiver", stream.streamId())
            .claims();
        assertThat(seen).isEqualTo(stream.claims());
        assertThat(seen.toString()).doesNotContain("approved-by", "2026-12-01");
    }

    @Test
    void streamIsNotedWhenItWasCreatedAndChanged() {
        SsfStreamConfiguration stream = this.transmitter.streamManagementService()
            .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        assertThat(stored(stream).metadata().createdAt()).isEqualTo(CREATED);
        assertThat(stored(stream).metadata().updatedAt()).isEqualTo(CREATED);
        assertThat(stored(stream).status().status()).isEqualTo(SsfStreamStatus.ENABLED);

        Instant updated = CREATED.plusSeconds(60);
        this.now.set(updated);
        this.transmitter.streamManagementService()
            .updateStream("receiver", stream.streamId(), SsfStreamRequest.builder().description("changed").build());
        assertThat(stored(stream).metadata().createdAt()).isEqualTo(CREATED);
        assertThat(stored(stream).metadata().updatedAt()).isEqualTo(updated);

        Instant paused = CREATED.plusSeconds(120);
        this.now.set(paused);
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.PAUSED, null);
        assertThat(stored(stream).metadata().createdAt()).isEqualTo(CREATED);
        assertThat(stored(stream).metadata().updatedAt()).isEqualTo(paused);

        // reading, verifying and polling are not changes
        this.now.set(CREATED.plusSeconds(180));
        this.transmitter.streamReaderService().getStream("receiver", stream.streamId());
        this.transmitter.streamManagementService().requestVerification("receiver", stream.streamId(), "abc");
        this.transmitter.streamManagementService()
            .addSubject("receiver", stream.streamId(), Map.of("format", "email", "email", "a@b.example"));
        assertThat(stored(stream).metadata().updatedAt()).isEqualTo(paused);
    }

    @Test
    void attributesOfTheApplicationSurviveChangesOfTheStream() {
        SsfStreamConfiguration stream = this.transmitter.streamManagementService()
            .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        assertThat(stored(stream).metadata().attributes()).isEmpty();
        SsfEventStream noted = stored(stream);
        this.streamStore.save(noted.toBuilder()
            .metadata(noted.metadata().withAttribute("client-id", "receiver-app").withAttribute("approved-by", "admin"))
            .build());

        this.transmitter.streamManagementService()
            .replaceStream("receiver", stream.streamId(), SsfStreamRequest.poll(List.of(), "replaced"));
        this.transmitter.streamManagementService()
            .updateStatus("receiver", stream.streamId(), SsfStreamStatus.DISABLED, "test");
        assertThat(stored(stream).metadata().attributes())
            .isEqualTo(Map.of("client-id", "receiver-app", "approved-by", "admin"));
        assertThat(stored(stream).metadata().attribute("client-id")).isEqualTo("receiver-app");

        SsfStreamMetadata without = stored(stream).metadata().withAttribute("approved-by", null);
        assertThat(without.attributes()).containsOnlyKeys("client-id");
        assertThat(without.attribute("approved-by")).isNull();
        assertThat(without.toString()).contains("client-id").doesNotContain("receiver-app");
    }

}
