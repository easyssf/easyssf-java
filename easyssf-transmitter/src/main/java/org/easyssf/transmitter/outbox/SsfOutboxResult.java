package org.easyssf.transmitter.outbox;

import java.time.Duration;
import java.time.Instant;

import org.easyssf.core.support.SsfAssert;

/**
 * The result of delivering one entry.
 *
 * @param outcome what became of it
 * @param message what went wrong or why it was put off, kept with the entry for whoever
 * operates the transmitter; {@code null} if it was delivered
 * @param notBefore for {@link SsfOutboxOutcome#DEFER}: from when on the entry is due
 * again, {@code null} for at once
 * @param delay for {@link SsfOutboxOutcome#DEFER}: how long to wait from now, used if
 * {@code notBefore} is {@code null}
 */
public record SsfOutboxResult(
        SsfOutboxOutcome outcome,
        String message,
        Instant notBefore,
        Duration delay
) {

    public SsfOutboxResult {
        SsfAssert.notNull(outcome, "outcome must not be null");
    }

    public static SsfOutboxResult delivered() {
        return new SsfOutboxResult(SsfOutboxOutcome.DELIVERED, null, null, null);
    }

    public static SsfOutboxResult retry(String message) {
        return new SsfOutboxResult(SsfOutboxOutcome.RETRY, message, null, null);
    }

    public static SsfOutboxResult defer(Instant notBefore, String reason) {
        return new SsfOutboxResult(SsfOutboxOutcome.DEFER, reason, notBefore, null);
    }

    public static SsfOutboxResult defer(Duration delay, String reason) {
        return new SsfOutboxResult(SsfOutboxOutcome.DEFER, reason, null, delay);
    }

    public static SsfOutboxResult deadLetter(String message) {
        return new SsfOutboxResult(SsfOutboxOutcome.DEAD_LETTER, message, null, null);
    }

    public static SsfOutboxResult orphaned(String message) {
        return new SsfOutboxResult(SsfOutboxOutcome.ORPHANED, message, null, null);
    }

}
