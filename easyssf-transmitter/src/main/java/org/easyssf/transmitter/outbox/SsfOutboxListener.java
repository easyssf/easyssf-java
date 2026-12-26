package org.easyssf.transmitter.outbox;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Is told what a {@link SsfOutboxDrainer drainer} does: for metrics, and to raise an
 * alarm about entries that were given up. Every method does nothing by default.
 *
 * <p>
 * A method about an entry is called after the transition was stored, with the entry as it
 * is then. What a listener throws is logged and changes nothing.
 */
public interface SsfOutboxListener {

    /**
     * A listener that does nothing.
     */
    SsfOutboxListener NOOP = new SsfOutboxListener() {
    };

    /**
     * Why an entry was given up.
     */
    enum DeadLetterCause {

        /**
         * The last attempt the {@link SsfOutboxBackoff backoff} allows failed.
         */
        ATTEMPTS_EXHAUSTED,

        /**
         * The handler said so ({@link SsfOutboxOutcome#DEAD_LETTER}): the destination
         * refused the entry.
         */
        HANDLER,

        /**
         * The destination is gone ({@link SsfOutboxOutcome#ORPHANED}).
         */
        ORPHANED,

        /**
         * The entry waited longer than {@link SsfOutboxSettings#pendingMaxAge()}.
         */
        PENDING_MAX_AGE,

        /**
         * The receiver reported an error for the entry when it fetched it (RFC 8936,
         * section 2.4, {@code setErrs}). A drainer does not come by it: the poll service
         * that takes the report tells the listener.
         */
        RECEIVER_ERROR

    }

    default void onTickStart(String kind) {
    }

    default void onTickEnd(SsfOutboxTickSummary summary) {
    }

    default void onDelivered(SsfOutboxEntry entry) {
    }

    /**
     * An attempt failed and the entry is tried again.
     * @param entry the entry; its attempts include the failed one
     */
    default void onRetryScheduled(SsfOutboxEntry entry, Instant nextAttemptAt, String reason) {
    }

    /**
     * The entry was put off without an attempt being counted.
     */
    default void onDeferred(SsfOutboxEntry entry, Instant notBefore, String reason) {
    }

    default void onDeadLetter(SsfOutboxEntry entry, DeadLetterCause cause, String reason) {
    }

    /**
     * @return a listener that tells all of the given ones, in that order; one that throws
     * does not keep the others from being told
     */
    static SsfOutboxListener composite(SsfOutboxListener... listeners) {
        List<SsfOutboxListener> all = Stream.of(listeners).filter((listener) -> listener != NOOP).toList();
        if (all.isEmpty()) {
            return NOOP;
        }
        if (all.size() == 1) {
            return all.getFirst();
        }
        return new SsfOutboxListener() {

            private final Logger logger = LoggerFactory.getLogger(SsfOutboxListener.class);

            private void each(java.util.function.Consumer<SsfOutboxListener> call) {
                for (SsfOutboxListener listener : all) {
                    try {
                        call.accept(listener);
                    }
                    catch (RuntimeException ex) {
                        this.logger.warn("A listener of the outbox failed", ex);
                    }
                }
            }

            @Override
            public void onTickStart(String kind) {
                each((listener) -> listener.onTickStart(kind));
            }

            @Override
            public void onTickEnd(SsfOutboxTickSummary summary) {
                each((listener) -> listener.onTickEnd(summary));
            }

            @Override
            public void onDelivered(SsfOutboxEntry entry) {
                each((listener) -> listener.onDelivered(entry));
            }

            @Override
            public void onRetryScheduled(SsfOutboxEntry entry, Instant nextAttemptAt, String reason) {
                each((listener) -> listener.onRetryScheduled(entry, nextAttemptAt, reason));
            }

            @Override
            public void onDeferred(SsfOutboxEntry entry, Instant notBefore, String reason) {
                each((listener) -> listener.onDeferred(entry, notBefore, reason));
            }

            @Override
            public void onDeadLetter(SsfOutboxEntry entry, DeadLetterCause cause, String reason) {
                each((listener) -> listener.onDeadLetter(entry, cause, reason));
            }

        };
    }

}
