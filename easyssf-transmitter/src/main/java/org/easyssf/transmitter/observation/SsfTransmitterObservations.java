package org.easyssf.transmitter.observation;

import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.easyssf.core.support.SsfAssert;

/**
 * Lets a tracer follow an event through a transmitter: from where the application
 * publishes it, over the SET that is queued for each stream, to the push that delivers
 * that SET, which may happen later and on another node. Every method does nothing by
 * default, {@link #NOOP} is what a transmitter has unless it is given another.
 *
 * <p>
 * The interface knows no tracing library. {@link MicrometerSsfTransmitterObservations}
 * implements it with the Observation API of Micrometer, which a Spring Boot application
 * traces with; an integration that traces with OpenTelemetry itself implements the three
 * methods with spans of kind internal, producer and consumer.
 *
 * <p>
 * What links a push to its publication is a small map a tracer writes when a SET is
 * queued ({@link #queued}) and reads when it is pushed ({@link #push}): the headers of
 * W3C Trace Context, {@code traceparent} and {@code tracestate}, for most tracers. The
 * transmitter keeps the map with the SET in its outbox and does not look into it.
 *
 * <p>
 * A receiver is told nothing of a trace, unless its registration says that its pushes
 * carry the trace context: then the request of a push gets the headers {@link #send}
 * hands out.
 */
public interface SsfTransmitterObservations {

    /**
     * Observes nothing.
     */
    SsfTransmitterObservations NOOP = new SsfTransmitterObservations() {
    };

    /**
     * An event the application publishes.
     *
     * @param issuer the issuer of the transmitter
     * @param eventType the event type, as a URI
     */
    record Publication(
            String issuer,
            String eventType
    ) {

        public Publication {
            SsfAssert.hasText(issuer, "issuer must not be empty");
            SsfAssert.hasText(eventType, "eventType must not be empty");
        }

    }

    /**
     * A SET of a stream.
     *
     * @param issuer the issuer of the transmitter
     * @param receiver the name of the receiver of the stream
     * @param streamId the identifier of the stream
     * @param jti the {@code jti} of the SET
     * @param eventType the event type of the SET, as a URI
     */
    record QueuedSet(
            String issuer,
            String receiver,
            String streamId,
            String jti,
            String eventType
    ) {

        public QueuedSet {
            SsfAssert.hasText(issuer, "issuer must not be empty");
            SsfAssert.hasText(streamId, "streamId must not be empty");
            SsfAssert.hasText(jti, "jti must not be empty");
            SsfAssert.hasText(eventType, "eventType must not be empty");
        }

    }

    /**
     * Observes the publication of an event: finding its streams, and signing and queueing
     * a SET for each. Not a push, which follows by itself.
     * @param publication the event
     * @param action publishes, and is run exactly once on the calling thread
     * @return what the action returned; what it throws is thrown on
     */
    default <T> T publish(Publication publication, Supplier<T> action) {
        return action.get();
    }

    /**
     * A SET is queued, on the thread that publishes its event and inside {@link #publish}
     * if the event was published by the application: a SET about a stream itself, such as
     * a verification event, is queued without.
     * @param set the SET
     * @param store queues the SET and is run exactly once on the calling thread. It is
     * handed what a push of the SET is linked to this moment by, which is kept with the
     * SET: empty if nothing is traced, names and values short strings, as HTTP headers
     * are. It says whether the SET was queued: not if its stream had it already, as it
     * has when an event is published twice at the same moment under one idempotency key
     * @return what {@code store} returned; what it throws is thrown on
     */
    default boolean queued(QueuedSet set, Predicate<Map<String, String>> store) {
        return store.test(Map.of());
    }

    /**
     * Observes one push of a SET, on the thread that pushes.
     * @param set the SET
     * @param carried what {@link #queued} returned for the SET, empty if nothing
     * @param action pushes, and is run exactly once on the calling thread
     * @param outcome names what the action returned, in a word such as {@code delivered}
     * or {@code retry}
     * @return what the action returned; what it throws is thrown on
     */
    default <T> T push(QueuedSet set, Map<String, String> carried, Supplier<T> action,
            Function<? super T, String> outcome) {
        return action.get();
    }

    /**
     * Observes the request of a push to a receiver that continues the trace of the
     * transmitter: called inside {@link #push}, and only where the registration of the
     * receiver says that its pushes carry the trace context
     * ({@code SsfReceiverRegistration#tracePropagation()}).
     * @param set the SET
     * @param exchange sends the request with the headers it is handed, and is run exactly
     * once on the calling thread: the trace context as the receiver reads it,
     * {@code traceparent} and {@code tracestate} for most tracers; empty, which is what
     * it is handed by default, if nothing is traced
     * @return what the exchange returned; what it throws is thrown on
     */
    default <T> T send(QueuedSet set, Function<Map<String, String>, T> exchange) {
        return exchange.apply(Map.of());
    }

}
