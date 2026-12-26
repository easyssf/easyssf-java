package org.easyssf.transmitter.outbox;

import java.time.Duration;

import org.easyssf.core.support.SsfAssert;

/**
 * How the entries of one kind are drained and how long they are kept: one for push
 * delivery, one for poll delivery, each with numbers of its own.
 */
public final class SsfOutboxSettings {

    private final String kind;

    private final String issuer;

    private final int batchSize;

    private final SsfOutboxBackoff backoff;

    private final Duration interval;

    private final Duration claimLease;

    private final Duration tickBudget;

    private final int perOwnerBatchSize;

    private final int deliveryConcurrency;

    private final boolean parallel;

    private final Duration pendingMaxAge;

    private final Duration deliveredRetention;

    private final Duration deadLetterRetention;

    private SsfOutboxSettings(Builder builder) {
        SsfAssert.isTrue(builder.tickBudget == null || builder.tickBudget.compareTo(builder.claimLease) < 0,
                "tickBudget must be shorter than claimLease");
        // both are counted from when an entry was queued: one that is given up for its
        // age would be removed by the tick that gave it up
        SsfAssert.isTrue(
                builder.pendingMaxAge == null || builder.deadLetterRetention == null
                        || builder.deadLetterRetention.compareTo(builder.pendingMaxAge) > 0,
                "deadLetterRetention must be longer than pendingMaxAge: both count from when an entry was queued");
        this.kind = builder.kind;
        this.issuer = builder.issuer;
        this.batchSize = builder.batchSize;
        this.backoff = builder.backoff;
        this.interval = builder.interval;
        this.claimLease = builder.claimLease;
        this.tickBudget = builder.tickBudget;
        this.perOwnerBatchSize = builder.perOwnerBatchSize;
        this.deliveryConcurrency = builder.deliveryConcurrency;
        this.parallel = builder.parallel;
        this.pendingMaxAge = builder.pendingMaxAge;
        this.deliveredRetention = builder.deliveredRetention;
        this.deadLetterRetention = builder.deadLetterRetention;
    }

    /**
     * @param kind the kind of the entries, see {@link SsfOutboxKinds}
     */
    public static Builder builder(String kind) {
        SsfAssert.hasText(kind, "kind must not be empty");
        return new Builder(kind);
    }

    public Builder toBuilder() {
        return new Builder(this.kind).issuer(this.issuer)
            .batchSize(this.batchSize)
            .backoff(this.backoff)
            .interval(this.interval)
            .claimLease(this.claimLease)
            .tickBudget(this.tickBudget)
            .perOwnerBatchSize(this.perOwnerBatchSize)
            .deliveryConcurrency(this.deliveryConcurrency)
            .parallel(this.parallel)
            .pendingMaxAge(this.pendingMaxAge)
            .deliveredRetention(this.deliveredRetention)
            .deadLetterRetention(this.deadLetterRetention);
    }

    public String kind() {
        return this.kind;
    }

    /**
     * @return the issuer whose entries are drained, {@code null} for the entries of every
     * issuer in the store
     */
    public String issuer() {
        return this.issuer;
    }

    /**
     * @return how many entries one tick claims at most
     */
    public int batchSize() {
        return this.batchSize;
    }

    public SsfOutboxBackoff backoff() {
        return this.backoff;
    }

    /**
     * @return how long a started drainer waits between two ticks, {@code null} for one
     * that ticks only when it is woken
     */
    public Duration interval() {
        return this.interval;
    }

    /**
     * @return how long a tick may hold the entries it claimed before another tick may
     * take them. It has to cover the tick budget and the slowest delivery; an entry whose
     * delivery outlives it may be delivered twice
     */
    public Duration claimLease() {
        return this.claimLease;
    }

    /**
     * @return how long one tick keeps delivering before it hands back what it did not get
     * to, {@code null} for as long as it takes. The first entry of a tick is delivered
     * whatever the budget
     */
    public Duration tickBudget() {
        return this.tickBudget;
    }

    /**
     * @return how many entries of one owner a tick takes before those of the next, 0 for
     * the oldest entries whoever owns them
     */
    public int perOwnerBatchSize() {
        return this.perOwnerBatchSize;
    }

    /**
     * @return to how many owners a tick delivers at the same time; the entries of one
     * owner are delivered one after another always
     */
    public int deliveryConcurrency() {
        return this.deliveryConcurrency;
    }

    /**
     * @return whether several drainers of these entries work at the same time, each on
     * owners of its own, rather than one after another under a lock; see
     * {@link SsfOutboxDrainer}
     */
    public boolean parallel() {
        return this.parallel;
    }

    /**
     * @return how long an entry may wait before it is given up, {@code null} for ever
     */
    public Duration pendingMaxAge() {
        return this.pendingMaxAge;
    }

    /**
     * @return how long a delivered entry is kept, {@code null} for ever
     */
    public Duration deliveredRetention() {
        return this.deliveredRetention;
    }

    /**
     * @return how long an entry that was given up is kept, counted from when it was
     * queued; {@code null} for ever. Longer than {@link #pendingMaxAge()}, so that an
     * entry given up for its age is there to be looked at for the difference at least
     */
    public Duration deadLetterRetention() {
        return this.deadLetterRetention;
    }

    /**
     * Builds {@link SsfOutboxSettings}.
     */
    public static final class Builder {

        private final String kind;

        private String issuer;

        private int batchSize = 100;

        private SsfOutboxBackoff backoff = SsfOutboxBackoff.DEFAULT;

        private Duration interval = Duration.ofSeconds(5);

        private Duration claimLease = Duration.ofMinutes(5);

        private Duration tickBudget;

        private int perOwnerBatchSize;

        private int deliveryConcurrency = 1;

        private boolean parallel;

        private Duration pendingMaxAge = Duration.ofDays(3);

        private Duration deliveredRetention = Duration.ofHours(1);

        private Duration deadLetterRetention = Duration.ofDays(7);

        private Builder(String kind) {
            this.kind = kind;
        }

        /**
         * @param issuer the issuer whose entries are drained; every issuer's by default
         */
        public Builder issuer(String issuer) {
            this.issuer = issuer;
            return this;
        }

        /**
         * @param batchSize how many entries one tick claims at most, 100 by default
         */
        public Builder batchSize(int batchSize) {
            SsfAssert.isTrue(batchSize > 0, "batchSize must be positive");
            this.batchSize = batchSize;
            return this;
        }

        /**
         * @param backoff {@link SsfOutboxBackoff#DEFAULT} by default
         */
        public Builder backoff(SsfOutboxBackoff backoff) {
            SsfAssert.notNull(backoff, "backoff must not be null");
            this.backoff = backoff;
            return this;
        }

        /**
         * @param interval how long to wait between two ticks, 5 seconds by default;
         * {@code null} for none
         */
        public Builder interval(Duration interval) {
            SsfAssert.isTrue(interval == null || interval.isPositive(), "interval must be positive");
            this.interval = interval;
            return this;
        }

        /**
         * @param claimLease 5 minutes by default
         */
        public Builder claimLease(Duration claimLease) {
            SsfAssert.isTrue(claimLease != null && claimLease.isPositive(), "claimLease must be positive");
            this.claimLease = claimLease;
            return this;
        }

        /**
         * @param tickBudget none by default; shorter than the claim lease
         */
        public Builder tickBudget(Duration tickBudget) {
            SsfAssert.isTrue(tickBudget == null || tickBudget.isPositive(), "tickBudget must be positive");
            this.tickBudget = tickBudget;
            return this;
        }

        /**
         * @param perOwnerBatchSize 0 by default: the oldest entries whoever owns them
         */
        public Builder perOwnerBatchSize(int perOwnerBatchSize) {
            SsfAssert.isTrue(perOwnerBatchSize >= 0, "perOwnerBatchSize must not be negative");
            this.perOwnerBatchSize = perOwnerBatchSize;
            return this;
        }

        /**
         * @param deliveryConcurrency 1 by default: one owner after another
         */
        public Builder deliveryConcurrency(int deliveryConcurrency) {
            SsfAssert.isTrue(deliveryConcurrency > 0, "deliveryConcurrency must be positive");
            this.deliveryConcurrency = deliveryConcurrency;
            return this;
        }

        /**
         * @param parallel {@code false} by default: one drainer at a time, under the
         * lock. {@code true} lets the drainers of several nodes deliver at the same time,
         * each to owners of its own and without a lock
         */
        public Builder parallel(boolean parallel) {
            this.parallel = parallel;
            return this;
        }

        /**
         * @param pendingMaxAge 3 days by default, above what the default backoff takes;
         * {@code null} to keep waiting entries for ever
         */
        public Builder pendingMaxAge(Duration pendingMaxAge) {
            this.pendingMaxAge = positiveOrNull(pendingMaxAge);
            return this;
        }

        /**
         * @param deliveredRetention 1 hour by default; {@code null} to keep delivered
         * entries for ever
         */
        public Builder deliveredRetention(Duration deliveredRetention) {
            this.deliveredRetention = positiveOrNull(deliveredRetention);
            return this;
        }

        /**
         * @param deadLetterRetention 7 days by default; {@code null} to keep entries that
         * were given up for ever. It has to be longer than the {@code pendingMaxAge}
         */
        public Builder deadLetterRetention(Duration deadLetterRetention) {
            this.deadLetterRetention = positiveOrNull(deadLetterRetention);
            return this;
        }

        private static Duration positiveOrNull(Duration duration) {
            return (duration != null && duration.isPositive()) ? duration : null;
        }

        public SsfOutboxSettings build() {
            return new SsfOutboxSettings(this);
        }

    }

}
