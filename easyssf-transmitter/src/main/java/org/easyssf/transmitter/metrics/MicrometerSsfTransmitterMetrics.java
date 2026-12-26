package org.easyssf.transmitter.metrics;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Records what a transmitter does with Micrometer.
 *
 * <table>
 * <caption>The meters</caption>
 * <tr>
 * <th>Meter</th>
 * <th>Counts</th>
 * <th>Tags besides {@code transmitter}</th>
 * </tr>
 * <tr>
 * <td>{@code easyssf.transmitter.events}</td>
 * <td>SETs made for a stream</td>
 * <td>{@code receiver}, {@code delivery}, {@code event}</td>
 * </tr>
 * <tr>
 * <td>{@code easyssf.transmitter.events.suppressed}</td>
 * <td>events a stream did not get</td>
 * <td>{@code receiver}, {@code reason}</td>
 * </tr>
 * <tr>
 * <td>{@code easyssf.transmitter.push} (timer)</td>
 * <td>push requests and how long receivers took</td>
 * <td>{@code receiver}, {@code outcome}</td>
 * </tr>
 * <tr>
 * <td>{@code easyssf.transmitter.dead.letters}</td>
 * <td>SETs that were given up</td>
 * <td>{@code receiver}, {@code delivery}, {@code cause}</td>
 * </tr>
 * <tr>
 * <td>{@code easyssf.transmitter.poll.requests}, {@code .poll.served},
 * {@code .poll.acknowledged}, {@code .poll.rejected}</td>
 * <td>poll requests, and the SETs they fetched, acknowledged and reported an error
 * for</td>
 * <td>{@code receiver}</td>
 * </tr>
 * <tr>
 * <td>{@code easyssf.transmitter.verifications}</td>
 * <td>verification events, and requests for one that were refused</td>
 * <td>{@code receiver}, {@code outcome}</td>
 * </tr>
 * <tr>
 * <td>{@code easyssf.transmitter.outbox.entries} (gauge)</td>
 * <td>entries of the outbox right now</td>
 * <td>{@code delivery}, {@code status}</td>
 * </tr>
 * </table>
 *
 * <p>
 * The gauge asks the outbox, which is a query on a database; the answer is kept for
 * {@link #setOutboxCountsMaxAge(Duration) ten seconds}.
 */
public class MicrometerSsfTransmitterMetrics implements SsfTransmitterMetrics {

    private static final Logger logger = LoggerFactory.getLogger(MicrometerSsfTransmitterMetrics.class);

    private static final String PREFIX = "easyssf.transmitter.";

    private final MeterRegistry registry;

    /** the gauges of each transmitter, to remove when it stops */
    private final Map<String, List<Meter.Id>> gauges = new ConcurrentHashMap<>();

    private UnaryOperator<String> transmitterLabels = UnaryOperator.identity();

    private Duration outboxCountsMaxAge = Duration.ofSeconds(10);

    public MicrometerSsfTransmitterMetrics(MeterRegistry registry) {
        SsfAssert.notNull(registry, "registry must not be null");
        this.registry = registry;
    }

    /**
     * @param transmitterLabels gives the label of a transmitter for its issuer: a short
     * name of a tenant in place of a URL, for example. The issuer by default
     */
    public void setTransmitterLabels(UnaryOperator<String> transmitterLabels) {
        SsfAssert.notNull(transmitterLabels, "transmitterLabels must not be null");
        this.transmitterLabels = transmitterLabels;
    }

    /**
     * @param outboxCountsMaxAge for how long the gauge of the outbox answers with what it
     * read last, ten seconds by default
     */
    public void setOutboxCountsMaxAge(Duration outboxCountsMaxAge) {
        SsfAssert.isTrue(outboxCountsMaxAge != null && !outboxCountsMaxAge.isNegative(),
                "outboxCountsMaxAge must not be negative");
        this.outboxCountsMaxAge = outboxCountsMaxAge;
    }

    @Override
    public void transmitterStarted(String issuer, SsfOutboxStore outbox) {
        List<Meter.Id> registered = new ArrayList<>();
        for (String kind : List.of(SsfOutboxKinds.PUSH, SsfOutboxKinds.POLL)) {
            OutboxCounts counts = new OutboxCounts(outbox, kind, issuer, this.outboxCountsMaxAge);
            for (SsfOutboxStatus status : SsfOutboxStatus.values()) {
                registered.add(Gauge.builder(PREFIX + "outbox.entries", counts, (read) -> read.count(status))
                    .description("Entries of the outbox of the SSF transmitter")
                    .tag("transmitter", transmitter(issuer))
                    .tag("delivery", delivery(kind))
                    .tag("status", label(status))
                    // nothing else holds the counts, and a gauge only holds them weakly
                    .strongReference(true)
                    .register(this.registry)
                    .getId());
            }
        }
        this.gauges.put(issuer, registered);
    }

    @Override
    public void transmitterStopped(String issuer) {
        List<Meter.Id> registered = this.gauges.remove(issuer);
        if (registered != null) {
            registered.forEach(this.registry::remove);
        }
    }

    @Override
    public void eventQueued(String issuer, String receiver, String deliveryMethod, String eventType) {
        String alias = SsfEventTypes.aliasOf(eventType);
        Counter.builder(PREFIX + "events")
            .description("SETs the SSF transmitter made for a stream")
            .tag("transmitter", transmitter(issuer))
            .tag("receiver", tag(receiver))
            .tag("delivery", tag(deliveryMethod))
            .tag("event", (alias != null) ? alias : tag(eventType))
            .register(this.registry)
            .increment();
    }

    @Override
    public void eventSuppressed(String issuer, String receiver, SuppressReason reason) {
        Counter.builder(PREFIX + "events.suppressed")
            .description("Events a stream of the SSF transmitter did not get")
            .tag("transmitter", transmitter(issuer))
            .tag("receiver", tag(receiver))
            .tag("reason", label(reason))
            .register(this.registry)
            .increment();
    }

    @Override
    public void pushed(String issuer, String receiver, PushOutcome outcome, Duration duration) {
        Timer.builder(PREFIX + "push")
            .description("Push requests of the SSF transmitter (RFC 8935)")
            .tag("transmitter", transmitter(issuer))
            .tag("receiver", tag(receiver))
            .tag("outcome", label(outcome))
            .register(this.registry)
            .record((duration != null) ? duration : Duration.ZERO);
    }

    @Override
    public void deadLettered(String issuer, String receiver, String deliveryMethod, String cause) {
        Counter.builder(PREFIX + "dead.letters")
            .description("SETs the SSF transmitter gave up")
            .tag("transmitter", transmitter(issuer))
            .tag("receiver", tag(receiver))
            .tag("delivery", tag(deliveryMethod))
            .tag("cause", tag(cause))
            .register(this.registry)
            .increment();
    }

    @Override
    public void polled(String issuer, String receiver, int served, int acknowledged, int rejected) {
        poll("requests", "Poll requests the SSF transmitter answered (RFC 8936)", issuer, receiver, 1);
        poll("served", "SETs the SSF transmitter handed out in poll responses", issuer, receiver, served);
        poll("acknowledged", "SETs receivers acknowledged in poll requests", issuer, receiver, acknowledged);
        poll("rejected", "SETs receivers reported an error for in poll requests", issuer, receiver, rejected);
    }

    private void poll(String what, String description, String issuer, String receiver, int amount) {
        Counter.builder(PREFIX + "poll." + what)
            .description(description)
            .tag("transmitter", transmitter(issuer))
            .tag("receiver", tag(receiver))
            .register(this.registry)
            .increment(amount);
    }

    @Override
    public void verificationRequested(String issuer, String receiver) {
        verification(issuer, receiver, "sent");
    }

    @Override
    public void verificationRefused(String issuer, String receiver) {
        verification(issuer, receiver, "rate_limited");
    }

    private void verification(String issuer, String receiver, String outcome) {
        Counter.builder(PREFIX + "verifications")
            .description("Verification events of the SSF transmitter, and requests for one that it refused")
            .tag("transmitter", transmitter(issuer))
            .tag("receiver", tag(receiver))
            .tag("outcome", outcome)
            .register(this.registry)
            .increment();
    }

    private String transmitter(String issuer) {
        return tag((issuer != null) ? this.transmitterLabels.apply(issuer) : null);
    }

    private static String delivery(String kind) {
        return SsfOutboxKinds.PUSH.equals(kind) ? "push" : "poll";
    }

    private static String label(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static String tag(String value) {
        return (value != null && !value.isBlank()) ? value : "unknown";
    }

    /**
     * How many entries of a kind a transmitter has in each status, read from the outbox
     * once for all gauges of the kind and kept for a while.
     */
    private static final class OutboxCounts {

        private final SsfOutboxStore outbox;

        private final String kind;

        private final String issuer;

        private final long maxAgeNanos;

        private volatile Map<SsfOutboxStatus, Long> counts = Map.of();

        private volatile long readAt;

        private volatile boolean read;

        private OutboxCounts(SsfOutboxStore outbox, String kind, String issuer, Duration maxAge) {
            this.outbox = outbox;
            this.kind = kind;
            this.issuer = issuer;
            this.maxAgeNanos = maxAge.toNanos();
        }

        private double count(SsfOutboxStatus status) {
            long now = System.nanoTime();
            if (!this.read || now - this.readAt >= this.maxAgeNanos) {
                try {
                    this.counts = this.outbox.countByStatus(this.kind, this.issuer);
                }
                catch (RuntimeException ex) {
                    // a gauge must not fail the scrape: the last answer stands
                    logger.debug("Could not count the entries of the outbox", ex);
                }
                this.readAt = now;
                this.read = true;
            }
            return this.counts.getOrDefault(status, 0L);
        }

    }

}
