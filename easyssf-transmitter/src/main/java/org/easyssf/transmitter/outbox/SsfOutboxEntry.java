package org.easyssf.transmitter.outbox;

import java.time.Instant;
import java.util.Objects;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.outbox.SsfOutboxListener.DeadLetterCause;

/**
 * One entry of the outbox: something that has to reach a destination, and what became of
 * it so far. For a transmitter that is a signed SET for a stream.
 *
 * <p>
 * An entry is classified twice: its {@link #kind() kind} names who delivers it (see
 * {@link SsfOutboxKinds}) and its {@link #type() type} what it is, the event type of a
 * SET. The {@link #owner() owner} is its destination, a stream, and the
 * {@link #container() container} what several owners belong to, the receiver of the
 * stream. The outbox does not look at the {@link #payload() payload} and the
 * {@link #metadata() metadata}.
 *
 * <p>
 * An entry does not change; the {@link SsfOutboxStore store} returns a new one for every
 * transition.
 */
public final class SsfOutboxEntry {

    private final String id;

    private final String kind;

    private final String issuer;

    private final String owner;

    private final String container;

    private final String correlationId;

    private final String type;

    private final SsfOutboxStatus status;

    private final String payload;

    private final String metadata;

    private final int attempts;

    private final Instant nextAttemptAt;

    private final String lastError;

    private final DeadLetterCause deadLetterCause;

    private final Instant createdAt;

    private final Instant settledAt;

    private final String claimToken;

    private final Instant claimedUntil;

    private SsfOutboxEntry(Builder builder) {
        SsfAssert.hasText(builder.kind, "kind must not be empty");
        SsfAssert.hasText(builder.issuer, "issuer must not be empty");
        SsfAssert.hasText(builder.owner, "owner must not be empty");
        SsfAssert.hasText(builder.correlationId, "correlationId must not be empty");
        SsfAssert.hasText(builder.type, "type must not be empty");
        SsfAssert.notNull(builder.payload, "payload must not be null");
        SsfAssert.notNull(builder.status, "status must not be null");
        SsfAssert.isTrue(builder.attempts >= 0, "attempts must not be negative");
        this.id = builder.id;
        this.kind = SsfOutboxKinds.of(builder.kind);
        this.issuer = builder.issuer;
        this.owner = builder.owner;
        this.container = builder.container;
        this.correlationId = builder.correlationId;
        this.type = builder.type;
        this.status = builder.status;
        this.payload = builder.payload;
        this.metadata = builder.metadata;
        this.attempts = builder.attempts;
        this.nextAttemptAt = builder.nextAttemptAt;
        this.lastError = builder.lastError;
        this.deadLetterCause = builder.deadLetterCause;
        this.createdAt = builder.createdAt;
        this.settledAt = builder.settledAt;
        this.claimToken = builder.claimToken;
        this.claimedUntil = builder.claimedUntil;
    }

    /**
     * Starts an entry to {@linkplain SsfOutboxStore#enqueue queue}.
     * @param owner whose entry it is: kind, issuer and stream
     * @param correlationId what the entry is known by to its owner, and by which it is
     * not queued twice: the {@code jti} of a SET
     * @param type what the entry is: the event type of a SET
     * @param payload what is delivered: the SET in JWS compact serialization
     */
    public static Builder builder(SsfOutboxOwner owner, String correlationId, String type, String payload) {
        SsfAssert.notNull(owner, "owner must not be null");
        Builder builder = new Builder();
        builder.kind = owner.kind();
        builder.issuer = owner.issuer();
        builder.owner = owner.name();
        builder.correlationId = correlationId;
        builder.type = type;
        builder.payload = payload;
        return builder;
    }

    /**
     * @return a builder that starts from this entry, for a store that records a
     * transition
     */
    public Builder toBuilder() {
        Builder builder = new Builder();
        builder.id = this.id;
        builder.kind = this.kind;
        builder.issuer = this.issuer;
        builder.owner = this.owner;
        builder.container = this.container;
        builder.correlationId = this.correlationId;
        builder.type = this.type;
        builder.status = this.status;
        builder.payload = this.payload;
        builder.metadata = this.metadata;
        builder.attempts = this.attempts;
        builder.nextAttemptAt = this.nextAttemptAt;
        builder.lastError = this.lastError;
        builder.deadLetterCause = this.deadLetterCause;
        builder.createdAt = this.createdAt;
        builder.settledAt = this.settledAt;
        builder.claimToken = this.claimToken;
        builder.claimedUntil = this.claimedUntil;
        return builder;
    }

    /**
     * @return the identifier the store gave the entry, {@code null} before it was queued
     */
    public String id() {
        return this.id;
    }

    public String kind() {
        return this.kind;
    }

    public String issuer() {
        return this.issuer;
    }

    /**
     * @return the name of the owner: the identifier of the stream
     */
    public String owner() {
        return this.owner;
    }

    /**
     * @return whose entry this is: kind, issuer and stream
     */
    public SsfOutboxOwner ownedBy() {
        return new SsfOutboxOwner(this.kind, this.issuer, this.owner);
    }

    /**
     * @return what the owner belongs to, the receiver of the stream; may be {@code null}
     */
    public String container() {
        return this.container;
    }

    /**
     * @return what the entry is known by to its owner: the {@code jti} of a SET
     */
    public String correlationId() {
        return this.correlationId;
    }

    public String type() {
        return this.type;
    }

    public SsfOutboxStatus status() {
        return this.status;
    }

    public String payload() {
        return this.payload;
    }

    /**
     * @return what whoever queued the entry noted with it; may be {@code null}
     */
    public String metadata() {
        return this.metadata;
    }

    /**
     * @return the delivery attempts counted so far, without one that is under way
     */
    public int attempts() {
        return this.attempts;
    }

    /**
     * @return from when on the entry is due
     */
    public Instant nextAttemptAt() {
        return this.nextAttemptAt;
    }

    /**
     * @return what went wrong with the last attempt, for whoever operates the
     * transmitter; may be {@code null}
     */
    public String lastError() {
        return this.lastError;
    }

    /**
     * @return why the entry was given up, as a value to tell entries apart by, where
     * {@link #lastError()} says it in words; {@code null} for an entry that was not given
     * up
     */
    public DeadLetterCause deadLetterCause() {
        return this.deadLetterCause;
    }

    public Instant createdAt() {
        return this.createdAt;
    }

    /**
     * @return when the entry was settled: delivered, or given up; {@code null} while it
     * waits. How long a settled entry is kept counts from here
     */
    public Instant settledAt() {
        return this.settledAt;
    }

    /**
     * @return the token of the tick of a drainer that delivers the entry right now,
     * {@code null} if none does
     */
    public String claimToken() {
        return this.claimToken;
    }

    /**
     * @return until when that tick may hold the entry, {@code null} if none does
     */
    public Instant claimedUntil() {
        return this.claimedUntil;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SsfOutboxEntry that && Objects.equals(this.id, that.id) && this.kind.equals(that.kind)
                && this.issuer.equals(that.issuer) && this.owner.equals(that.owner)
                && Objects.equals(this.container, that.container) && this.correlationId.equals(that.correlationId)
                && this.type.equals(that.type) && this.status == that.status && this.payload.equals(that.payload)
                && Objects.equals(this.metadata, that.metadata) && this.attempts == that.attempts
                && Objects.equals(this.nextAttemptAt, that.nextAttemptAt)
                && Objects.equals(this.lastError, that.lastError) && this.deadLetterCause == that.deadLetterCause
                && Objects.equals(this.createdAt, that.createdAt) && Objects.equals(this.settledAt, that.settledAt)
                && Objects.equals(this.claimToken, that.claimToken)
                && Objects.equals(this.claimedUntil, that.claimedUntil);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.id, this.kind, this.issuer, this.owner, this.correlationId, this.status,
                this.attempts);
    }

    /**
     * Without the payload, which is a signed SET and may hold personal data.
     */
    @Override
    public String toString() {
        return "SsfOutboxEntry[id=" + this.id + ", kind=" + this.kind + ", issuer=" + this.issuer + ", owner="
                + this.owner + ", container=" + this.container + ", correlationId=" + this.correlationId + ", type="
                + this.type + ", status=" + this.status + ", attempts=" + this.attempts + ", nextAttemptAt="
                + this.nextAttemptAt + "]";
    }

    /**
     * Builds an {@link SsfOutboxEntry}. Whoever queues an entry sets the container, the
     * metadata, the status and from when it is due; the rest is the store's.
     */
    public static final class Builder {

        private String id;

        private String kind;

        private String issuer;

        private String owner;

        private String container;

        private String correlationId;

        private String type;

        private SsfOutboxStatus status = SsfOutboxStatus.PENDING;

        private String payload;

        private String metadata;

        private int attempts;

        private Instant nextAttemptAt;

        private String lastError;

        private DeadLetterCause deadLetterCause;

        private Instant createdAt;

        private Instant settledAt;

        private String claimToken;

        private Instant claimedUntil;

        private Builder() {
        }

        public Builder id(String id) {
            this.id = id;
            return this;
        }

        public Builder kind(String kind) {
            this.kind = kind;
            return this;
        }

        /**
         * @param container what the owner belongs to: the receiver of the stream
         */
        public Builder container(String container) {
            this.container = container;
            return this;
        }

        /**
         * @param status {@link SsfOutboxStatus#PENDING} by default;
         * {@link SsfOutboxStatus#HELD} for an entry of a stream that is paused
         */
        public Builder status(SsfOutboxStatus status) {
            this.status = status;
            return this;
        }

        public Builder metadata(String metadata) {
            this.metadata = metadata;
            return this;
        }

        public Builder attempts(int attempts) {
            this.attempts = attempts;
            return this;
        }

        /**
         * @param nextAttemptAt from when on the entry is due; at once if {@code null} or
         * in the past
         */
        public Builder nextAttemptAt(Instant nextAttemptAt) {
            this.nextAttemptAt = nextAttemptAt;
            return this;
        }

        public Builder lastError(String lastError) {
            this.lastError = lastError;
            return this;
        }

        /**
         * @param deadLetterCause why the entry was given up, {@code null} for an entry
         * that was not
         */
        public Builder deadLetterCause(DeadLetterCause deadLetterCause) {
            this.deadLetterCause = deadLetterCause;
            return this;
        }

        public Builder createdAt(Instant createdAt) {
            this.createdAt = createdAt;
            return this;
        }

        public Builder settledAt(Instant settledAt) {
            this.settledAt = settledAt;
            return this;
        }

        /**
         * @param claimToken the token of the tick that holds the entry, {@code null} for
         * none
         * @param claimedUntil until when it may hold it
         */
        public Builder claim(String claimToken, Instant claimedUntil) {
            this.claimToken = claimToken;
            this.claimedUntil = (claimToken != null) ? claimedUntil : null;
            return this;
        }

        public SsfOutboxEntry build() {
            return new SsfOutboxEntry(this);
        }

    }

}
