package org.easyssf.transmitter.observation;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.support.SsfAssert;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.Kind;
import io.micrometer.observation.transport.ReceiverContext;
import io.micrometer.observation.transport.SenderContext;

/**
 * {@link SsfTransmitterObservations} with the Observation API of Micrometer. An
 * application whose {@link ObservationRegistry} has a tracing handler gets three spans
 * for an event that is pushed to a stream:
 *
 * <ul>
 * <li>{@value #PUBLISH}, around the publication of the event</li>
 * <li>{@value #ENQUEUE}, of kind producer, for each SET that is queued; its trace context
 * is kept with the SET</li>
 * <li>{@value #DELIVER}, of kind consumer, around each push of that SET, with the span
 * before as its parent, whenever and wherever the push happens</li>
 * </ul>
 *
 * <p>
 * The key values of low cardinality are {@code event} (the alias of the event type, or
 * its URI), {@code receiver} and, for a push, {@code outcome}; the issuer, the stream and
 * the {@code jti} are of high cardinality. A registry that makes timers of observations
 * makes one for each of the three names.
 *
 * <p>
 * Nothing is sent to the receiver: the request of a push carries no trace context, which
 * would tell a third party of the traces of the transmitter.
 */
public class MicrometerSsfTransmitterObservations implements SsfTransmitterObservations {

    /**
     * The name of the observation of a publication.
     */
    public static final String PUBLISH = "easyssf.transmitter.publish";

    /**
     * The name of the observation of a SET that is queued.
     */
    public static final String ENQUEUE = "easyssf.transmitter.enqueue";

    /**
     * The name of the observation of a push.
     */
    public static final String DELIVER = "easyssf.transmitter.deliver";

    private final ObservationRegistry registry;

    public MicrometerSsfTransmitterObservations(ObservationRegistry registry) {
        SsfAssert.notNull(registry, "registry must not be null");
        this.registry = registry;
    }

    @Override
    public <T> T publish(Publication publication, Supplier<T> action) {
        return Observation.createNotStarted(PUBLISH, this.registry)
            .contextualName("ssf publish " + event(publication.eventType()))
            .lowCardinalityKeyValue("event", event(publication.eventType()))
            .highCardinalityKeyValue("issuer", publication.issuer())
            .observe(action);
    }

    @Override
    public Map<String, String> queued(QueuedSet set) {
        if (this.registry.isNoop()) {
            return Map.of();
        }
        Map<String, String> carried = new LinkedHashMap<>();
        SenderContext<Map<String, String>> context = new SenderContext<>(Map::put, Kind.PRODUCER);
        context.setCarrier(carried);
        context.setRemoteServiceName(set.receiver());
        // a moment, not a stretch of time: the propagation writes when it starts
        of(Observation.createNotStarted(ENQUEUE, () -> context, this.registry), "ssf enqueue", set).start().stop();
        return carried;
    }

    @Override
    public <T> T push(QueuedSet set, Map<String, String> carried, Supplier<T> action,
            Function<? super T, String> outcome) {
        ReceiverContext<Map<String, String>> context = new ReceiverContext<>(Map::get, Kind.CONSUMER);
        context.setCarrier((carried != null) ? carried : Map.of());
        context.setRemoteServiceName(set.receiver());
        Observation observation = of(Observation.createNotStarted(DELIVER, () -> context, this.registry), "ssf push",
                set);
        return observation.observe(() -> {
            T result = action.get();
            String named = outcome.apply(result);
            observation.lowCardinalityKeyValue("outcome", (named != null) ? named : "none");
            return result;
        });
    }

    private static Observation of(Observation observation, String name, QueuedSet set) {
        return observation.contextualName(name + " " + event(set.eventType()))
            .lowCardinalityKeyValue("event", event(set.eventType()))
            .lowCardinalityKeyValue("receiver", (set.receiver() != null) ? set.receiver() : "none")
            .highCardinalityKeyValue("issuer", set.issuer())
            .highCardinalityKeyValue("stream", set.streamId())
            .highCardinalityKeyValue("jti", set.jti());
    }

    private static String event(String eventType) {
        String alias = SsfEventTypes.aliasOf(eventType);
        return (alias != null) ? alias : eventType;
    }

}
