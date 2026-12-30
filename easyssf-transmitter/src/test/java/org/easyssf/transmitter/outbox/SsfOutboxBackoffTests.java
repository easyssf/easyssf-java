package org.easyssf.transmitter.outbox;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SsfOutboxBackoffTests {

    @Test
    void backoffWithoutAttemptsOrDelaysIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SsfOutboxBackoff(0, List.of(Duration.ofSeconds(1))));
        assertThatIllegalArgumentException().isThrownBy(() -> new SsfOutboxBackoff(3, List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> new SsfOutboxBackoff(3, List.of(Duration.ofSeconds(-1))));
    }

    @Test
    void delaysFollowTheAttemptsAndTheLastOneRepeats() {
        SsfOutboxBackoff backoff = new SsfOutboxBackoff(5, List.of(Duration.ofSeconds(1), Duration.ofSeconds(10)));
        assertThat(backoff.delayAfter(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(backoff.delayAfter(2)).isEqualTo(Duration.ofSeconds(10));
        assertThat(backoff.delayAfter(4)).isEqualTo(Duration.ofSeconds(10));
        assertThat(backoff.isExhausted(4)).isFalse();
        assertThat(backoff.isExhausted(5)).isTrue();
        // four waits between five attempts
        assertThat(backoff.maxRetryDuration()).isEqualTo(Duration.ofSeconds(31));
    }

    @Test
    void defaultBackoffWaitsEveryOneOfItsDelays() {
        SsfOutboxBackoff backoff = SsfOutboxBackoff.DEFAULT;
        // an attempt more than there are delays, or the last delay is never waited
        assertThat(backoff.maxAttempts()).isEqualTo(backoff.delays().size() + 1);
        assertThat(backoff.maxRetryDuration())
            .isEqualTo(backoff.delays().stream().reduce(Duration.ZERO, Duration::plus))
            .isBetween(Duration.ofHours(31), Duration.ofHours(32));
    }

    @Test
    void entriesMayWaitLongerThanTheDefaultBackoffTakes() {
        assertThat(SsfOutboxSettings.builder(SsfOutboxKinds.PUSH).build().pendingMaxAge())
            .isGreaterThan(SsfOutboxBackoff.DEFAULT.maxRetryDuration());
    }

    @Test
    void tickBudgetHasToBeShorterThanTheLease() {
        assertThatIllegalArgumentException().isThrownBy(() -> SsfOutboxSettings.builder(SsfOutboxKinds.PUSH)
            .claimLease(Duration.ofSeconds(30))
            .tickBudget(Duration.ofSeconds(30))
            .build());
    }

}
