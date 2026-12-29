package org.easyssf.transmitter.delivery.push;

import java.net.URI;
import java.text.ParseException;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.metrics.SsfTransmitterMetrics;
import org.easyssf.transmitter.observation.SsfTransmitterObservations;
import org.easyssf.transmitter.outbox.SsfOutboxDelivery;
import org.easyssf.transmitter.outbox.SsfOutboxDeliveryHandler;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxResult;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfSecretStore;
import org.easyssf.transmitter.stream.SsfStreamStore;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Pushes the SETs of the outbox to their receivers (RFC 8935): the handler of the kind
 * {@link SsfOutboxKinds#PUSH}.
 *
 * <p>
 * The stream of a SET is read when the SET is pushed, so that it goes to the endpoint and
 * with the authorization the stream has then. A SET whose stream is gone, disabled or no
 * longer pushed to is given up as orphaned, and so is one for an endpoint the transmitter
 * does not push to any more.
 */
public class SsfPushDeliveryHandler implements SsfOutboxDeliveryHandler {

    /**
     * how long a SET of a paused stream is put off, should one be found pending: pausing
     * holds what waits, so that is a SET queued while the stream was being paused
     */
    private static final Duration PAUSED_DELAY = Duration.ofSeconds(30);

    /**
     * the member of the metadata of an entry that holds what the tracer wants kept
     */
    private static final String TRACE = "trace";

    /** the member of the metadata of an entry that holds the generation of its stream */
    private static final String GENERATION = "generation";

    private final SsfStreamStore streamStore;

    private final SsfSetPusher pusher;

    private final SsfTransmitterMetrics metrics;

    private final Function<SsfEventStream, Set<String>> statusIndependentEventTypes;

    private final Function<SsfEventStream, Optional<String>> pushEndpointRefusal;

    private final SsfSecretStore secretStore;

    private final SsfReceiverRegistrationStore receiverRegistrations;

    private final SsfTransmitterObservations observations;

    public SsfPushDeliveryHandler(SsfStreamStore streamStore, SsfSetPusher pusher) {
        this(streamStore, pusher, SsfTransmitterMetrics.NOOP);
    }

    /**
     * @param metrics is told of every push and how long the receiver took
     */
    public SsfPushDeliveryHandler(SsfStreamStore streamStore, SsfSetPusher pusher, SsfTransmitterMetrics metrics) {
        this(streamStore, pusher, metrics, SsfTransmitterSettings.statusIndependentEventTypes(false));
    }

    /**
     * @param statusIndependentEventTypes the event types that are pushed to a paused and
     * a disabled stream too, see
     * {@link SsfTransmitterSettings#statusIndependentEventTypes(boolean)}
     */
    public SsfPushDeliveryHandler(SsfStreamStore streamStore, SsfSetPusher pusher, SsfTransmitterMetrics metrics,
            Collection<String> statusIndependentEventTypes) {
        this(streamStore, pusher, metrics, constant(statusIndependentEventTypes));
    }

    private static Function<SsfEventStream, Set<String>> constant(Collection<String> eventTypes) {
        SsfAssert.notNull(eventTypes, "statusIndependentEventTypes must not be null");
        Set<String> same = Set.copyOf(eventTypes);
        return (stream) -> same;
    }

    /**
     * @param statusIndependentEventTypes the event types that are pushed to a stream also
     * while it is paused or disabled, which the registration of its receiver may say; it
     * is asked for a stream that is not enabled only
     */
    public SsfPushDeliveryHandler(SsfStreamStore streamStore, SsfSetPusher pusher, SsfTransmitterMetrics metrics,
            Function<SsfEventStream, Set<String>> statusIndependentEventTypes) {
        this(builder(streamStore, pusher).metrics(metrics).statusIndependentEventTypes(statusIndependentEventTypes));
    }

    /**
     * @param builder what the handler pushes with and by which rules, see
     * {@link #builder(SsfStreamStore, SsfSetPusher)}
     */
    protected SsfPushDeliveryHandler(Builder builder) {
        SsfAssert.notNull(builder, "builder must not be null");
        this.streamStore = builder.streamStore;
        this.pusher = builder.pusher;
        this.metrics = builder.metrics;
        this.statusIndependentEventTypes = builder.statusIndependentEventTypes;
        this.pushEndpointRefusal = builder.pushEndpointRefusal;
        this.secretStore = builder.secretStore;
        this.receiverRegistrations = builder.receiverRegistrationStore;
        this.observations = builder.observations;
    }

    /**
     * @param streamStore where the streams are kept
     * @param pusher sends a SET to a push endpoint
     */
    public static Builder builder(SsfStreamStore streamStore, SsfSetPusher pusher) {
        return new Builder(streamStore, pusher);
    }

    /**
     * Builds an {@link SsfPushDeliveryHandler}. What is not set is as the constructors
     * have it: no metrics, the event types of
     * {@link SsfTransmitterSettings#statusIndependentEventTypes(boolean)} without
     * verification, every endpoint is pushed to, and the header of a stream is the one
     * kept with it.
     */
    public static final class Builder {

        private final SsfStreamStore streamStore;

        private final SsfSetPusher pusher;

        private SsfTransmitterMetrics metrics = SsfTransmitterMetrics.NOOP;

        private Function<SsfEventStream, Set<String>> statusIndependentEventTypes = constant(
                SsfTransmitterSettings.statusIndependentEventTypes(false));

        private Function<SsfEventStream, Optional<String>> pushEndpointRefusal = (stream) -> Optional.empty();

        private SsfSecretStore secretStore = SsfSecretStore.plain();

        private SsfReceiverRegistrationStore receiverRegistrationStore = new InMemorySsfReceiverRegistrationStore();

        private SsfTransmitterObservations observations = SsfTransmitterObservations.NOOP;

        private Builder(SsfStreamStore streamStore, SsfSetPusher pusher) {
            SsfAssert.notNull(streamStore, "streamStore must not be null");
            SsfAssert.notNull(pusher, "pusher must not be null");
            this.streamStore = streamStore;
            this.pusher = pusher;
        }

        /**
         * @param metrics is told of every push and how long the receiver took
         */
        public Builder metrics(SsfTransmitterMetrics metrics) {
            SsfAssert.notNull(metrics, "metrics must not be null");
            this.metrics = metrics;
            return this;
        }

        /**
         * @param statusIndependentEventTypes the event types that are pushed to a stream
         * also while it is paused or disabled, which the registration of its receiver may
         * say; it is asked for a stream that is not enabled only
         */
        public Builder statusIndependentEventTypes(Function<SsfEventStream, Set<String>> statusIndependentEventTypes) {
            SsfAssert.notNull(statusIndependentEventTypes, "statusIndependentEventTypes must not be null");
            this.statusIndependentEventTypes = statusIndependentEventTypes;
            return this;
        }

        /**
         * @param pushEndpointRefusal why the transmitter does not push to the endpoint of
         * a stream, empty if it does: what its
         * {@link org.easyssf.transmitter.stream.SsfPushEndpointPolicy} says right before
         * a push. The policy allowed the endpoint when the stream was created, but a host
         * name may lead somewhere else by now, and the rules may have changed. It is
         * asked on the thread that pushes, as it may look the host up. A SET for an
         * endpoint that is refused is given up
         */
        public Builder pushEndpointRefusal(Function<SsfEventStream, Optional<String>> pushEndpointRefusal) {
            SsfAssert.notNull(pushEndpointRefusal, "pushEndpointRefusal must not be null");
            this.pushEndpointRefusal = pushEndpointRefusal;
            return this;
        }

        /**
         * @param secretStore where the header a receiver wants on its pushes is kept: the
         * stream has what stands for it, and the header is asked for right before a push,
         * on the thread that pushes. A push whose header cannot be had is tried again
         */
        public Builder secretStore(SsfSecretStore secretStore) {
            SsfAssert.notNull(secretStore, "secretStore must not be null");
            this.secretStore = secretStore;
            return this;
        }

        /**
         * @param receiverRegistrationStore what is known of the receivers, which the
         * pusher is told with every push, for an {@link SsfPushAuthorizer} that goes by
         * it. By default nothing is known
         */
        public Builder receiverRegistrationStore(SsfReceiverRegistrationStore receiverRegistrationStore) {
            SsfAssert.notNull(receiverRegistrationStore, "receiverRegistrationStore must not be null");
            this.receiverRegistrationStore = receiverRegistrationStore;
            return this;
        }

        /**
         * @param observations is told of every push, for a tracer, with what was kept
         * with the SET when it was queued; nothing by default
         */
        public Builder observations(SsfTransmitterObservations observations) {
            SsfAssert.notNull(observations, "observations must not be null");
            this.observations = observations;
            return this;
        }

        public SsfPushDeliveryHandler build() {
            return new SsfPushDeliveryHandler(this);
        }

    }

    @Override
    public String kind() {
        return SsfOutboxKinds.PUSH;
    }

    @Override
    public SsfOutboxDelivery prepare(SsfOutboxEntry entry) {
        SsfEventStream stream = this.streamStore.find(entry.issuer(), entry.owner()).orElse(null);
        if (stream == null || (entry.container() != null && !entry.container().equals(stream.receiver()))) {
            return orphaned(entry, "the stream is gone");
        }
        // the event that tells of a status goes to a paused and a disabled stream too,
        // and so does a verification event unless the transmitter holds it back
        boolean aboutStatus = !stream.isEnabled()
                && this.statusIndependentEventTypes.apply(stream).contains(entry.type());
        if (stream.isDisabled() && !aboutStatus) {
            return orphaned(entry, "the stream is disabled");
        }
        if (isOfAnEarlierGeneration(entry, stream)
                && !this.statusIndependentEventTypes.apply(stream).contains(entry.type())) {
            return orphaned(entry, "queued before the stream was disabled");
        }
        if (!stream.isPush()) {
            return orphaned(entry, "the stream is not pushed to");
        }
        if (!stream.isEnabled() && !aboutStatus) {
            return SsfOutboxDelivery.settled(SsfOutboxResult.defer(PAUSED_DELAY, "the stream is paused"));
        }
        URI endpoint = stream.configuration().deliveryEndpointUrl();
        if (endpoint == null) {
            return SsfOutboxDelivery.settled(SsfOutboxResult.deadLetter("the stream has no push endpoint"));
        }
        // what stands for the header, see SsfSecretStore
        String authorizationReference = stream.pushAuthorizationHeader();
        SsfTransmitterObservations.QueuedSet set = new SsfTransmitterObservations.QueuedSet(entry.issuer(),
                stream.receiver(), stream.streamId(), entry.correlationId(), entry.type());
        Map<String, String> carried = carried(entry.metadata());
        return () -> this.observations.push(set, carried, () -> push(entry, stream, endpoint, authorizationReference),
                (result) -> result.outcome().name().toLowerCase(Locale.ROOT));
    }

    /**
     * What is kept with a SET in the outbox for the tracer: a JSON object with what
     * {@link SsfTransmitterObservations#queued} returned under {@code trace}.
     * @return {@code null} if there is nothing to keep
     */
    public static String metadata(Map<String, String> carried) {
        return metadata(carried, 0);
    }

    /**
     * What is kept with a SET in the outbox: what the tracer wants kept, under
     * {@code trace}, and the generation of the stream the SET was queued for, under
     * {@code generation}, if it is not the first.
     * @param generation
     * {@link org.easyssf.transmitter.stream.SsfStreamMetadata#generation()} of the stream
     * as the publisher read it
     * @return {@code null} if there is nothing to keep
     */
    public static String metadata(Map<String, String> carried, long generation) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (generation > 0) {
            metadata.put(GENERATION, generation);
        }
        if (carried != null && !carried.isEmpty()) {
            metadata.put(TRACE, new LinkedHashMap<String, Object>(carried));
        }
        return metadata.isEmpty() ? null : JSONObjectUtils.toJSONString(metadata);
    }

    /**
     * The generation of the stream a SET was queued for, as {@link #metadata(Map, long)}
     * wrote it; the first, zero, for an entry that says nothing of it.
     */
    public static long generation(String metadata) {
        if (metadata == null || metadata.isBlank()) {
            return 0;
        }
        try {
            return (JSONObjectUtils.parse(metadata).get(GENERATION) instanceof Number generation)
                    ? generation.longValue() : 0;
        }
        catch (ParseException ex) {
            return 0;
        }
    }

    /**
     * Whether a SET was queued for its stream as it was before it was last disabled: by a
     * publisher that had read the stream before and queued the SET after. A disabled
     * stream keeps nothing for later (SSF 1.0, section 8.1.2), so such a SET is not
     * delivered, also not once the stream is enabled again. The events that are sent
     * whatever the status is are not asked about.
     */
    public static boolean isOfAnEarlierGeneration(SsfOutboxEntry entry, SsfEventStream stream) {
        return stream.metadata().generation() > 0 && generation(entry.metadata()) < stream.metadata().generation();
    }

    /**
     * Reads back what {@link #metadata(Map)} wrote; empty for anything else, as an entry
     * may have been queued by something that notes other things with it.
     */
    static Map<String, String> carried(String metadata) {
        if (metadata == null || metadata.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> carried = new LinkedHashMap<>();
            if (JSONObjectUtils.parse(metadata).get(TRACE) instanceof Map<?, ?> trace) {
                trace.forEach((name, value) -> {
                    if (name instanceof String && value instanceof String) {
                        carried.put((String) name, (String) value);
                    }
                });
            }
            return carried;
        }
        catch (ParseException ex) {
            return Map.of();
        }
    }

    private SsfOutboxResult push(SsfOutboxEntry entry, SsfEventStream stream, URI endpoint,
            String authorizationReference) {
        String encodedSet = entry.payload();
        String receiver = stream.receiver();
        Optional<String> refusal = this.pushEndpointRefusal.apply(stream);
        if (refusal.isPresent()) {
            // not tried again: the operator sees it among what was given up, and
            // queues it anew when the endpoint is one to push to again
            this.metrics.pushed(entry.issuer(), receiver, SsfTransmitterMetrics.PushOutcome.NOT_ALLOWED, Duration.ZERO);
            return SsfOutboxResult.deadLetter("the push endpoint is not allowed: " + refusal.get());
        }
        String authorizationHeader = null;
        if (authorizationReference != null) {
            try {
                authorizationHeader = this.secretStore.resolve(
                        new SsfSecretStore.Context(entry.issuer(), receiver, stream.streamId()),
                        authorizationReference);
            }
            catch (RuntimeException ex) {
                // where secrets are kept may be away for a moment; never pushed
                // without the header the receiver asked for
                this.metrics.pushed(entry.issuer(), receiver, SsfTransmitterMetrics.PushOutcome.RETRY, Duration.ZERO);
                return SsfOutboxResult.retry("the authorization of the push could not be had: " + ex);
            }
            if (authorizationHeader == null) {
                this.metrics.pushed(entry.issuer(), receiver, SsfTransmitterMetrics.PushOutcome.RETRY, Duration.ZERO);
                return SsfOutboxResult.retry("the authorization of the push could not be had: it is gone");
            }
        }
        long started = System.nanoTime();
        Optional<SsfReceiverRegistration> registration = this.receiverRegistrations.findByName(entry.issuer(),
                receiver);
        SsfPushAuthorizer.Context.Builder context = SsfPushAuthorizer.Context
            .builder(entry.issuer(), receiver, stream.streamId())
            .registration(registration)
            .authorizationHeader(authorizationHeader);
        SsfSetPusher.Result push;
        if (registration.flatMap(SsfReceiverRegistration::tracePropagation).orElse(false)) {
            // agreed with this receiver: its pushes carry the trace of the transmitter
            push = this.observations.send(
                    new SsfTransmitterObservations.QueuedSet(entry.issuer(), receiver, stream.streamId(),
                            entry.correlationId(), entry.type()),
                    (headers) -> this.pusher.push(endpoint, encodedSet, context.traceHeaders(headers).build()));
        }
        else {
            push = this.pusher.push(endpoint, encodedSet, context.build());
        }
        this.metrics.pushed(entry.issuer(), receiver, outcomeOf(push), Duration.ofNanos(System.nanoTime() - started));
        return resultOf(push);
    }

    private SsfOutboxDelivery orphaned(SsfOutboxEntry entry, String reason) {
        this.metrics.pushed(entry.issuer(), entry.container(), SsfTransmitterMetrics.PushOutcome.ORPHANED,
                Duration.ZERO);
        return SsfOutboxDelivery.settled(SsfOutboxResult.orphaned(reason));
    }

    private static SsfTransmitterMetrics.PushOutcome outcomeOf(SsfSetPusher.Result push) {
        return switch (push.outcome()) {
            case ACCEPTED -> SsfTransmitterMetrics.PushOutcome.DELIVERED;
            case REFUSED -> SsfTransmitterMetrics.PushOutcome.REFUSED;
            default -> (push.retryAfter() != null) ? SsfTransmitterMetrics.PushOutcome.DEFERRED
                    : SsfTransmitterMetrics.PushOutcome.RETRY;
        };
    }

    /**
     * What a push means for the SET in the outbox. Public for whoever pushes from
     * somewhere else, a consumer of a topic for example, and wants the same rules.
     */
    public static SsfOutboxResult resultOf(SsfSetPusher.Result push) {
        SsfAssert.notNull(push, "push must not be null");
        return switch (push.outcome()) {
            case ACCEPTED -> SsfOutboxResult.delivered();
            // the receiver would refuse the same SET again (RFC 8935, section 2.3)
            case REFUSED -> SsfOutboxResult.deadLetter("HTTP " + push.status() + " " + push.error()
                    + ((push.description() != null) ? ": " + push.description() : ""));
            // a receiver that asks for patience is not counted a failed attempt
            default -> (push.retryAfter() != null) ? SsfOutboxResult.defer(push.retryAfter(), push.error())
                    : SsfOutboxResult.retry(push.error());
        };
    }

}
