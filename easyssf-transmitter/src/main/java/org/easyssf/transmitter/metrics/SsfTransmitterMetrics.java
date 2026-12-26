package org.easyssf.transmitter.metrics;

import java.time.Duration;

import org.easyssf.transmitter.outbox.SsfOutboxStore;

/**
 * Is told what a transmitter does, to count and time it. Every method does nothing by
 * default; {@link MicrometerSsfTransmitterMetrics} records with Micrometer.
 *
 * <p>
 * A transmitter is named by its issuer and a receiver by its name, which become labels:
 * the number of series grows with the number of receivers.
 */
public interface SsfTransmitterMetrics {

    /**
     * Metrics that record nothing.
     */
    SsfTransmitterMetrics NOOP = new SsfTransmitterMetrics() {
    };

    /**
     * Why a stream did not get an event that was published.
     */
    enum SuppressReason {

        /**
         * The stream is disabled (SSF 1.0, section 8.1.2).
         */
        STREAM_DISABLED,

        /**
         * The stream does not deliver the event type.
         */
        EVENT_NOT_REQUESTED,

        /**
         * What the receiver registered about the subject rules the event out (SSF 1.0,
         * section 8.1.3).
         */
        SUBJECT,

        /**
         * The filter of the application refused the event for the stream.
         */
        FILTER,

        /**
         * The event was published before under the same idempotency key, and the stream
         * has its SET from then.
         */
        DUPLICATE,

        /**
         * The SET of the event is larger than the transmitter allows
         * ({@code SsfTransmitterSettings.maxSetSize}); publishing the event failed.
         */
        TOO_LARGE

    }

    /**
     * What became of one push request.
     */
    enum PushOutcome {

        /**
         * The receiver took the SET.
         */
        DELIVERED,

        /**
         * The receiver refused the SET (RFC 8935, section 2.3); it is not sent again.
         */
        REFUSED,

        /**
         * The receiver asked for patience ({@code Retry-After}).
         */
        DEFERRED,

        /**
         * The push failed and is tried again, unless it was the last attempt.
         */
        RETRY,

        /**
         * Nothing was sent: the stream of the SET is gone.
         */
        ORPHANED,

        /**
         * Nothing was sent: the transmitter does not push to the endpoint of the stream
         * (any more), as its {@code SsfPushEndpointPolicy} says.
         */
        NOT_ALLOWED

    }

    /**
     * A transmitter started: its outbox can be looked at from now on.
     * @param issuer the issuer of the transmitter
     * @param outbox where its SETs wait
     */
    default void transmitterStarted(String issuer, SsfOutboxStore outbox) {
    }

    /**
     * A transmitter was closed.
     */
    default void transmitterStopped(String issuer) {
    }

    /**
     * A SET was made for a stream and handed to the delivery.
     * @param deliveryMethod {@code push} or {@code poll}
     * @param eventType the event type, as a URI
     */
    default void eventQueued(String issuer, String receiver, String deliveryMethod, String eventType) {
    }

    /**
     * A stream did not get an event that was published.
     */
    default void eventSuppressed(String issuer, String receiver, SuppressReason reason) {
    }

    /**
     * A SET was pushed, or found to have nowhere to go.
     * @param duration how long the receiver took to answer
     */
    default void pushed(String issuer, String receiver, PushOutcome outcome, Duration duration) {
    }

    /**
     * A SET was given up.
     * @param deliveryMethod {@code push} or {@code poll}
     * @param cause why: {@code attempts_exhausted}, {@code handler} for a SET the
     * receiver refused, {@code orphaned} or {@code pending_max_age}
     */
    default void deadLettered(String issuer, String receiver, String deliveryMethod, String cause) {
    }

    /**
     * A poll request was answered (RFC 8936).
     * @param served how many SETs the response carried
     * @param acknowledged how many SETs the request acknowledged
     * @param rejected how many SETs the request reported an error for
     */
    default void polled(String issuer, String receiver, int served, int acknowledged, int rejected) {
    }

    /**
     * A verification event was queued for a stream (SSF 1.0, section 8.1.4).
     */
    default void verificationRequested(String issuer, String receiver) {
    }

    /**
     * A verification request of a receiver was refused with 429: it came sooner after the
     * one before than {@code min_verification_interval} allows (SSF 1.0, section
     * 8.1.4.2). Many of them tell of a receiver that asks in a loop.
     */
    default void verificationRefused(String issuer, String receiver) {
    }

}
