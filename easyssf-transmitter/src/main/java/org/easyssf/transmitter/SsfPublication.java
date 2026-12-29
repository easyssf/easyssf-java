package org.easyssf.transmitter;

import java.util.Map;

import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * An event to publish, with what may be said about its publication besides the event and
 * its subject: the key it is published under if it may be published more than once, and
 * the transaction it belongs to. Immutable;
 * {@link SsfTransmitter#publish(SsfPublication)} takes it.
 */
public final class SsfPublication {

    private final String eventType;

    private final SsfSubject subject;

    private final Map<String, Object> payload;

    private final String idempotencyKey;

    private final String transactionId;

    private SsfPublication(Builder builder) {
        this.eventType = builder.eventType;
        this.subject = builder.subject;
        this.payload = SsfCollections.copyOf((builder.payload != null) ? builder.payload : Map.of());
        this.idempotencyKey = builder.idempotencyKey;
        this.transactionId = builder.transactionId;
    }

    /**
     * Starts the publication of an event of any family.
     * @param event the event
     * @param subject whom or what the event is about
     */
    public static Builder builder(SsfEvent event, SsfSubject subject) {
        SsfAssert.notNull(event, "event must not be null");
        return builder(event.eventType(), subject).payload(event.payload());
    }

    /**
     * Starts the publication of an event.
     * @param eventType the event type (alias or URI)
     * @param subject the subject of the event
     */
    public static Builder builder(String eventType, SsfSubject subject) {
        SsfAssert.hasText(eventType, "eventType must not be empty");
        SsfAssert.isTrue(subject != null && !subject.isEmpty(), "subject must not be empty");
        return new Builder(eventType, subject);
    }

    /**
     * The event type, as it was given: an alias or a URI.
     */
    public String eventType() {
        return this.eventType;
    }

    public SsfSubject subject() {
        return this.subject;
    }

    /**
     * The event payload, empty if there is none.
     */
    public Map<String, Object> payload() {
        return this.payload;
    }

    /**
     * Names the event for the transmitter, {@code null} for an event that is published
     * once, see {@link SsfTransmitter#publish(SsfEvent, SsfSubject, String)}.
     */
    public String idempotencyKey() {
        return this.idempotencyKey;
    }

    /**
     * The {@code txn} of the SETs of the event (RFC 8417, section 2.2), {@code null} for
     * one the transmitter makes.
     */
    public String transactionId() {
        return this.transactionId;
    }

    @Override
    public String toString() {
        return "SsfPublication[eventType=" + this.eventType + ", transactionId=" + this.transactionId + "]";
    }

    /**
     * Builds a {@link SsfPublication}.
     */
    public static final class Builder {

        private final String eventType;

        private final SsfSubject subject;

        private Map<String, Object> payload;

        private String idempotencyKey;

        private String transactionId;

        private Builder(String eventType, SsfSubject subject) {
            this.eventType = eventType;
            this.subject = subject;
        }

        /**
         * @param payload the event payload, may be {@code null}
         */
        public Builder payload(Map<String, Object> payload) {
            this.payload = payload;
            return this;
        }

        /**
         * @param idempotencyKey names the event for the transmitter, the same whenever
         * the same event is published, see
         * {@link SsfTransmitter#publish(SsfEvent, SsfSubject, String)}
         */
        public Builder idempotencyKey(String idempotencyKey) {
            SsfAssert.hasText(idempotencyKey, "idempotencyKey must not be empty");
            this.idempotencyKey = idempotencyKey;
            return this;
        }

        /**
         * @param transactionId the {@code txn} of the SETs of the event (RFC 8417,
         * section 2.2): the same for the events of different types that one occurrence
         * causes, a workload that is disabled and its credentials that are revoked with
         * it, so that a receiver sees that they belong together. Without it the event
         * gets one of its own, see
         * {@link org.easyssf.transmitter.set.SsfSetFactory#newTransactionId()}
         */
        public Builder transactionId(String transactionId) {
            SsfAssert.hasText(transactionId, "transactionId must not be empty");
            this.transactionId = transactionId;
            return this;
        }

        public SsfPublication build() {
            return new SsfPublication(this);
        }

    }

}
