package org.easyssf.transmitter.delivery.poll;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.metrics.SsfTransmitterMetrics;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxListener;
import org.easyssf.transmitter.outbox.SsfOutboxListener.DeadLetterCause;
import org.easyssf.transmitter.outbox.SsfOutboxOwner;
import org.easyssf.transmitter.outbox.SsfOutboxSetMetadata;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamReaderService;
import org.easyssf.transmitter.stream.SsfTransmitterException;
import org.easyssf.transmitter.stream.SsfTransmitterException.Reason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@link SsfPollService} that answers from the {@link SsfOutboxStore outbox} at once,
 * also for {@code returnImmediately: false}: long polling is optional (RFC 8936, section
 * 2.2), and this one does not hold requests. What the receiver acknowledges is recorded
 * as delivered. A SET the receiver reports an error for is given up, as the receiver
 * would refuse it again. A paused or disabled stream returns nothing.
 *
 * <p>
 * It reads the entries of the kind {@link SsfOutboxKinds#POLL} that
 * {@link org.easyssf.transmitter.delivery.SsfOutboxSetDelivery} wrote for the stream.
 */
public class DefaultSsfPollService implements SsfPollService {

    private static final Logger logger = LoggerFactory.getLogger(DefaultSsfPollService.class);

    /**
     * How often one poll reads what waits for a stream, where it drops SETs of an earlier
     * generation of it and reads again for the places they took.
     */
    private static final int MAX_READS = 4;

    private final SsfTransmitterSettings settings;

    private final SsfStreamReaderService streams;

    private final SsfOutboxStore outboxStore;

    private final SsfTransmitterMetrics metrics;

    private final Function<SsfEventStream, Set<String>> statusIndependentEventTypes;

    private final SsfOutboxListener outboxListener;

    /**
     * @param settings the settings of the transmitter: its issuer, and the most SETs a
     * poll response carries
     * @param streams finds the stream of a receiver
     * @param outboxStore where the SETs of the streams wait
     */
    public DefaultSsfPollService(SsfTransmitterSettings settings, SsfStreamReaderService streams,
            SsfOutboxStore outboxStore) {
        this(settings, streams, outboxStore, SsfTransmitterMetrics.NOOP);
    }

    /**
     * @param metrics is told of every poll request and what it fetched and settled
     */
    public DefaultSsfPollService(SsfTransmitterSettings settings, SsfStreamReaderService streams,
            SsfOutboxStore outboxStore, SsfTransmitterMetrics metrics) {
        this(settings, streams, outboxStore, metrics,
                (stream) -> SsfTransmitterSettings.statusIndependentEventTypes(false));
    }

    /**
     * @param statusIndependentEventTypes the event types a stream hands out also while it
     * is paused or disabled, which the registration of its receiver may say; it is asked
     * for a stream that is not enabled, and for a SET that was queued before its stream
     * was last disabled
     */
    public DefaultSsfPollService(SsfTransmitterSettings settings, SsfStreamReaderService streams,
            SsfOutboxStore outboxStore, SsfTransmitterMetrics metrics,
            Function<SsfEventStream, Set<String>> statusIndependentEventTypes) {
        this(settings, streams, outboxStore, metrics, statusIndependentEventTypes, SsfOutboxListener.NOOP);
    }

    /**
     * @param outboxListener is told of a SET the receiver reported an error for (RFC
     * 8936, section 2.4, {@code setErrs}): it is given up with the cause
     * {@link DeadLetterCause#RECEIVER_ERROR}
     */
    public DefaultSsfPollService(SsfTransmitterSettings settings, SsfStreamReaderService streams,
            SsfOutboxStore outboxStore, SsfTransmitterMetrics metrics,
            Function<SsfEventStream, Set<String>> statusIndependentEventTypes, SsfOutboxListener outboxListener) {
        SsfAssert.notNull(outboxListener, "outboxListener must not be null");
        this.outboxListener = outboxListener;
        SsfAssert.notNull(statusIndependentEventTypes, "statusIndependentEventTypes must not be null");
        this.statusIndependentEventTypes = statusIndependentEventTypes;
        SsfAssert.notNull(metrics, "metrics must not be null");
        this.metrics = metrics;
        SsfAssert.notNull(settings, "settings must not be null");
        SsfAssert.notNull(streams, "streams must not be null");
        SsfAssert.notNull(outboxStore, "outboxStore must not be null");
        this.settings = settings;
        this.streams = streams;
        this.outboxStore = outboxStore;
    }

    @Override
    public Map<String, Object> poll(String receiver, String streamId, Map<String, Object> request) {
        SsfEventStream stream = this.streams.getEventStream(receiver, streamId);
        if (stream.isPush()) {
            throw new SsfTransmitterException(Reason.NOT_FOUND, "The stream is not polled");
        }
        SsfOutboxOwner owner = new SsfOutboxOwner(SsfOutboxKinds.POLL, this.settings.issuer(), stream.streamId());
        Map<String, Object> poll = (request != null) ? request : Map.of();
        // the whole request is read before any of it is acted on: a request that is
        // refused (RFC 8936, section 2.4.4 answers with 400) has acknowledged nothing
        List<String> acknowledged = strings(poll.get(SsfDeliveryProtocol.ACK), SsfDeliveryProtocol.ACK);
        // the receiver would report the same error for the same SET again
        Map<String, String> reasons = new LinkedHashMap<>();
        if (poll.get(SsfDeliveryProtocol.SET_ERRS) != null) {
            if (!(poll.get(SsfDeliveryProtocol.SET_ERRS) instanceof Map<?, ?> errors)) {
                throw new SsfTransmitterException(Reason.INVALID_REQUEST, "setErrs must be an object");
            }
            errors.forEach((jti, error) -> reasons.put(String.valueOf(jti), String.valueOf(error)));
        }
        int maxEvents = this.settings.maxPollEvents();
        if (poll.get(SsfDeliveryProtocol.MAX_EVENTS) != null) {
            // as a double: a number that is too large or too small for an int would wrap
            // to one that looks good, and -0.5 would be cut to 0
            double asked = (poll.get(SsfDeliveryProtocol.MAX_EVENTS) instanceof Number number) ? number.doubleValue()
                    : Double.NaN;
            if (Double.isNaN(asked) || asked < 0 || asked != Math.rint(asked)) {
                throw new SsfTransmitterException(Reason.INVALID_REQUEST,
                        "maxEvents must be an integer that is not negative");
            }
            maxEvents = (asked >= this.settings.maxPollEvents()) ? this.settings.maxPollEvents() : (int) asked;
        }
        int settled = 0;
        int rejected = 0;
        if (!acknowledged.isEmpty()) {
            settled = this.outboxStore.acknowledge(owner, acknowledged).size();
        }
        if (!reasons.isEmpty()) {
            List<SsfOutboxEntry> refused = this.outboxStore.reject(owner, reasons);
            rejected = refused.size();
            refused.forEach((dead) -> givenUp(stream, dead, reasons.get(dead.correlationId())));
        }
        Map<String, String> sets = new LinkedHashMap<>();
        SsfEventStream now = stream;
        // read again where SETs of an earlier generation were dropped: they took places
        // of the answer that the SETs behind them are to have, or a receiver that asks
        // for one SET at a time waits an interval for each that was dropped. No more
        // often than this, so that one poll does not clear an outbox of any size
        for (int read = 0; read < MAX_READS; read++) {
            List<SsfOutboxEntry> pending = this.outboxStore.findPending(owner, maxEvents);
            // the stream as it is now that what waits for it is read, not as it was when
            // the poll began: disabled and enabled again meanwhile, it has another
            // generation, and what was read may be of the one before as well as of this
            // one
            now = this.streams.refresh(stream);
            // the answer is of this read alone: the stream may have been disabled and
            // enabled again since the read before, and what that one found is then of
            // an earlier generation too. It is still waiting and read again if it is not
            sets.clear();
            if (now.isPush()) {
                // pushed to by now: what waited went that way with the change
                break;
            }
            List<String> earlier = handOut(now, pending, sets);
            if (earlier.isEmpty()) {
                break;
            }
            this.outboxStore.delete(SsfOutboxKinds.POLL, earlier);
        }
        this.metrics.polled(this.settings.issuer(), stream.receiver(), sets.size(), settled, rejected);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put(SsfDeliveryProtocol.SETS, sets);
        response.put(SsfDeliveryProtocol.MORE_AVAILABLE,
                now.isEnabled() && this.outboxStore.count(owner, SsfOutboxStatus.PENDING) > sets.size());
        return response;
    }

    /**
     * Puts what the stream hands out of what waits for it into the answer.
     * @param sets the answer, by {@code jti}; what is in it already stays
     * @return the ids of the entries of an earlier generation, which are to be dropped
     */
    private List<String> handOut(SsfEventStream now, List<SsfOutboxEntry> pending, Map<String, String> sets) {
        // a stream that is paused or disabled hands out the event that says so (SSF
        // 1.0, section 8.1.5), a verification event unless the transmitter holds it
        // back, and nothing else; what else waits for it is held
        Set<String> whateverStatus = now.isEnabled() ? Set.of() : this.statusIndependentEventTypes.apply(now);
        // and never what was queued for the stream as it was before it was last
        // disabled, by a publisher that had read it before: that is dropped
        Set<String> whateverGeneration = null;
        List<String> earlier = new ArrayList<>();
        for (SsfOutboxEntry entry : pending) {
            if (SsfOutboxSetMetadata.isOfAnEarlierGeneration(entry, now.metadata().generation())) {
                // asked for when there is such an entry only, which is seldom: it may
                // take a look at the registration of the receiver
                if (whateverGeneration == null) {
                    whateverGeneration = now.isEnabled() ? this.statusIndependentEventTypes.apply(now) : whateverStatus;
                }
                if (!whateverGeneration.contains(entry.type())) {
                    earlier.add(entry.id());
                    continue;
                }
            }
            if (now.isEnabled() || whateverStatus.contains(entry.type())) {
                sets.put(entry.correlationId(), entry.payload());
            }
        }
        return earlier;
    }

    /**
     * A SET the receiver reported an error for counts as a dead letter like one that was
     * given up for another cause, and the listener of the outbox is told of it.
     */
    private void givenUp(SsfEventStream stream, SsfOutboxEntry dead, String reason) {
        logger.warn("The receiver of stream " + stream.streamId() + " reported an error for SET " + dead.correlationId()
                + ": " + reason + "; it is not sent again");
        this.metrics.deadLettered(this.settings.issuer(), stream.receiver(), "poll",
                DeadLetterCause.RECEIVER_ERROR.name().toLowerCase(Locale.ROOT));
        try {
            this.outboxListener.onDeadLetter(dead, DeadLetterCause.RECEIVER_ERROR, reason);
        }
        catch (RuntimeException ex) {
            // as with the drainer: what a listener throws changes nothing
            logger.warn("A listener of the outbox failed", ex);
        }
    }

    private static List<String> strings(Object value, String name) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof Collection<?> values) || !values.stream().allMatch(String.class::isInstance)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, name + " must be an array of strings");
        }
        return values.stream().map(String.class::cast).toList();
    }

}
