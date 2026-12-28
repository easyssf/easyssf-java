package org.easyssf.transmitter.outbox;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Whether the outbox can be reached, asked as often as a health endpoint is.
 */
class SsfOutboxHealthTests {

    private final AtomicInteger asked = new AtomicInteger();

    private final AtomicReference<RuntimeException> down = new AtomicReference<>();

    private final SsfOutboxStore outbox = new InMemorySsfOutboxStore() {
        @Override
        public Optional<SsfOutboxEntry> find(String id) {
            SsfOutboxHealthTests.this.asked.incrementAndGet();
            if (SsfOutboxHealthTests.this.down.get() != null) {
                throw SsfOutboxHealthTests.this.down.get();
            }
            return super.find(id);
        }
    };

    @Test
    void outboxThatCannotBeReachedIsToldWithWhy() {
        SsfOutboxHealth health = new SsfOutboxHealth(this.outbox, Duration.ZERO);
        assertThat(health.failure()).isEmpty();
        IllegalStateException gone = new IllegalStateException("the database is away");
        this.down.set(gone);
        assertThat(health.failure()).containsSame(gone);
        this.down.set(null);
        assertThat(health.failure()).isEmpty();
        assertThat(this.asked).hasValue(3);
    }

    @Test
    void answerIsKeptSoThatTheOutboxIsNotAskedEveryTime() {
        SsfOutboxHealth health = new SsfOutboxHealth(this.outbox);
        assertThat(health.failure()).isEmpty();
        this.down.set(new IllegalStateException("the database is away"));
        // within the ten seconds an answer is kept for
        assertThat(health.failure()).isEmpty();
        assertThat(this.asked).hasValue(1);
        assertThatIllegalArgumentException().isThrownBy(() -> new SsfOutboxHealth(this.outbox, Duration.ofSeconds(-1)));
        assertThatIllegalArgumentException().isThrownBy(() -> new SsfOutboxHealth(null));
    }

}
