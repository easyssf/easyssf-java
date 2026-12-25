package org.easyssf.transmitter.contract;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A clock that stands still until a test lets time pass.
 */
public final class TestClock implements InstantSource {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-01-01T12:00:00Z"));

    @Override
    public Instant instant() {
        return this.now.get();
    }

    public void advance(Duration duration) {
        this.now.updateAndGet((now) -> now.plus(duration));
    }

}
