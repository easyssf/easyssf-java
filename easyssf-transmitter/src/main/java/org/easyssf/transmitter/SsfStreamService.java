package org.easyssf.transmitter;

import java.net.URI;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.SsfTransmitterException.Reason;
import org.easyssf.transmitter.delivery.SsfEventDispatcher;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamMetadata;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The stream management of a transmitter (SSF 1.0, section 8.1) without HTTP: a receiver
 * creates, reads, updates, replaces and deletes its stream, reads and sets its status,
 * registers subjects and asks for a verification event. Every operation names the
 * receiver that asks, and a receiver reaches its own streams only. A receiver has one
 * stream, a second one is refused.
 *
 * <p>
 * {@code SsfTransmitterEndpoints} maps the requests of receivers onto it; an application
 * uses it to manage streams on behalf of a receiver, or to look at one.
 */
public class SsfStreamService {

    private static final Logger logger = LoggerFactory.getLogger(SsfStreamService.class);

    private static final Set<String> STATUSES = Set.of(SsfStreamStatus.ENABLED, SsfStreamStatus.PAUSED,
            SsfStreamStatus.DISABLED);

    private final SsfTransmitterSettings settings;

    /**
     * Held while a stream is created or changed: both read the store and then write to
     * it, and two receivers, or one receiver twice, must not do that at the same time. A
     * lock rather than synchronized, which pins virtual threads before JDK 24.
     */
    private final ReentrantLock streamChangeLock = new ReentrantLock();

    private final SsfStreamStore streamStore;

    private final SsfStreamSubjectStore subjectStore;

    private final SsfEventDispatcher dispatcher;

    private final Function<String, URI> pollEndpoint;

    private final InstantSource clock;

    private final Consumer<SsfEventStream> verificationListener;

    SsfStreamService(SsfTransmitterSettings settings, SsfStreamStore streamStore, SsfStreamSubjectStore subjectStore,
            SsfEventDispatcher dispatcher, Function<String, URI> pollEndpoint, InstantSource clock,
            Consumer<SsfEventStream> verificationListener) {
        this.settings = settings;
        this.streamStore = streamStore;
        this.subjectStore = subjectStore;
        this.dispatcher = dispatcher;
        this.pollEndpoint = pollEndpoint;
        this.clock = clock;
        this.verificationListener = verificationListener;
    }

    /**
     * Creates the stream of a receiver (SSF 1.0, section 8.1.1.1). Without a delivery the
     * stream is polled.
     * @param request what the receiver supplies
     * @throws SsfTransmitterException if this transmitter does not offer the delivery or
     * the receiver has a stream already
     */
    public SsfStreamConfiguration createStream(String receiver, SsfStreamRequest request) {
        SsfAssert.hasText(receiver, "receiver must not be empty");
        SsfAssert.notNull(request, "request must not be null");
        checkDelivery(request);
        this.streamChangeLock.lock();
        try {
            if (!this.streamStore.findByReceiver(this.settings.issuer(), receiver).isEmpty()) {
                throw new SsfTransmitterException(Reason.CONFLICT, "The receiver has a stream already");
            }
            String streamId = UUID.randomUUID().toString();
            SsfEventStream stream = SsfEventStream.builder(receiver)
                .configuration(configuration(streamId, receiver, request))
                .request(request)
                .metadata(SsfStreamMetadata.createdAt(this.clock.instant()))
                .build();
            this.streamStore.save(stream);
            logger.info("Created stream " + streamId + " of receiver " + receiver + " ("
                    + stream.configuration().deliveryMethod() + ")");
            return stream.configuration();
        }
        finally {
            this.streamChangeLock.unlock();
        }
    }

    /**
     * The streams of a receiver (SSF 1.0, section 8.1.1.2).
     */
    public List<SsfStreamConfiguration> getStreams(String receiver) {
        return this.streamStore.findByReceiver(this.settings.issuer(), receiver)
            .stream()
            .map(SsfEventStream::configuration)
            .toList();
    }

    /**
     * @throws SsfTransmitterException if the receiver has no such stream
     */
    public SsfStreamConfiguration getStream(String receiver, String streamId) {
        return getEventStream(receiver, streamId).configuration();
    }

    /**
     * Changes what the request names of a stream (SSF 1.0, section 8.1.1.3).
     * @param changes the members to change
     */
    public SsfStreamConfiguration updateStream(String receiver, String streamId, SsfStreamRequest changes) {
        return change(receiver, streamId, changes, true);
    }

    /**
     * Replaces what the receiver supplied for a stream (SSF 1.0, section 8.1.1.4): what
     * the request does not name is removed.
     */
    public SsfStreamConfiguration replaceStream(String receiver, String streamId, SsfStreamRequest replacement) {
        return change(receiver, streamId, replacement, false);
    }

    private SsfStreamConfiguration change(String receiver, String streamId, SsfStreamRequest request, boolean merge) {
        SsfAssert.notNull(request, "request must not be null");
        this.streamChangeLock.lock();
        SsfEventStream changed;
        try {
            SsfEventStream stream = getEventStream(receiver, streamId);
            SsfStreamRequest supplied = merge ? stream.request().merge(request) : request;
            checkDelivery(supplied);
            changed = stream.toBuilder()
                .configuration(configuration(stream.streamId(), receiver, supplied))
                .request(supplied)
                .metadata(stream.metadata().withUpdatedAt(this.clock.instant()))
                .build();
            this.streamStore.save(changed);
        }
        finally {
            this.streamChangeLock.unlock();
        }
        logger.info((merge ? "Updated" : "Replaced") + " stream " + changed.streamId());
        this.dispatcher.resume(changed);
        return changed.configuration();
    }

    /**
     * Deletes a stream (SSF 1.0, section 8.1.1.5) and what waits for it.
     * @throws SsfTransmitterException if the receiver has no such stream
     */
    public void deleteStream(String receiver, String streamId) {
        SsfEventStream stream = getEventStream(receiver, streamId);
        this.streamStore.delete(this.settings.issuer(), stream.streamId());
        this.dispatcher.discard(stream);
        this.subjectStore.clear(this.settings.issuer(), stream.streamId());
        logger.info("Deleted stream " + stream.streamId() + " of receiver " + receiver);
    }

    /**
     * The status of a stream (SSF 1.0, section 8.1.2.1).
     */
    public SsfStreamStatus getStatus(String receiver, String streamId) {
        return getEventStream(receiver, streamId).status();
    }

    /**
     * Sets the status of a stream (SSF 1.0, section 8.1.2.2). A paused stream keeps its
     * events until it is enabled again, a disabled one drops what waits and what comes
     * (section 8.1.2).
     * @param status {@code enabled}, {@code paused} or {@code disabled}
     * @param reason why, may be {@code null}
     */
    public SsfStreamStatus updateStatus(String receiver, String streamId, String status, String reason) {
        if (status == null || !STATUSES.contains(status)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "status must be one of " + STATUSES);
        }
        this.streamChangeLock.lock();
        SsfEventStream changed;
        try {
            SsfEventStream stream = getEventStream(receiver, streamId);
            changed = stream.toBuilder()
                .status(status, reason)
                .metadata(stream.metadata().withUpdatedAt(this.clock.instant()))
                .build();
            this.streamStore.save(changed);
        }
        finally {
            this.streamChangeLock.unlock();
        }
        if (changed.isDisabled()) {
            this.dispatcher.discard(changed);
        }
        logger.info("Stream " + changed.streamId() + " is " + status);
        this.dispatcher.resume(changed);
        return changed.status();
    }

    /**
     * Adds a subject to a stream (SSF 1.0, section 8.1.3.2). Where streams get the events
     * of the subjects they follow only ({@code default_subjects} {@code NONE}), the
     * stream follows the subject from now on. Where they get the events of every subject
     * ({@code ALL}), a subject the receiver had removed is no longer left out (section
     * 7.1).
     */
    public void addSubject(String receiver, String streamId, Map<String, Object> subject) {
        checkSubject(subject);
        String stream = getEventStream(receiver, streamId).streamId();
        if (this.settings.deliversRegisteredSubjectsOnly()) {
            this.subjectStore.register(this.settings.issuer(), stream, subject, SsfStreamSubjectStore.Kind.FOLLOWED);
        }
        else {
            this.subjectStore.unregister(this.settings.issuer(), stream, subject);
        }
    }

    /**
     * Removes a subject from a stream (SSF 1.0, section 8.1.3.3): the stream does not get
     * its events any more. Where streams get the events of every subject
     * ({@code default_subjects} {@code ALL}), that is noted as an exclusion (section
     * 7.1); otherwise the stream stops following the subject, and one it did not follow
     * is ignored.
     */
    public void removeSubject(String receiver, String streamId, Map<String, Object> subject) {
        checkSubject(subject);
        String stream = getEventStream(receiver, streamId).streamId();
        if (this.settings.deliversRegisteredSubjectsOnly()) {
            this.subjectStore.unregister(this.settings.issuer(), stream, subject);
        }
        else {
            this.subjectStore.register(this.settings.issuer(), stream, subject, SsfStreamSubjectStore.Kind.EXCLUDED);
        }
    }

    private static void checkSubject(Map<String, Object> subject) {
        SsfSubject parsed = SsfSubject.from(subject);
        if (parsed.identifier() == null && parsed.members().isEmpty()) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "subject must be a subject identifier");
        }
    }

    /**
     * Queues a verification event for a stream (SSF 1.0, section 8.1.4.2). Its subject is
     * the stream (section 8.1.4.1). A disabled stream gets none.
     * @param state the state the event echoes, may be {@code null}
     */
    public void requestVerification(String receiver, String streamId, String state) {
        SsfEventStream stream = getEventStream(receiver, streamId);
        // SSF 1.0, section 4.1.9 asks for a txn; a verification is a transaction of its
        // own
        this.dispatcher.dispatch(stream, SsfEventTypes.SSF_STREAM_VERIFICATION,
                SsfSubjectIdentifiers.opaque(stream.streamId()), (state != null) ? Map.of("state", state) : Map.of());
        logger.debug("SsfStreamVerification: requested for stream " + stream.streamId());
        this.verificationListener.accept(stream);
    }

    /**
     * The stream of a receiver as the transmitter keeps it, with what the receiver does
     * not see of it.
     * @throws SsfTransmitterException if the receiver has no such stream
     */
    public SsfEventStream getEventStream(String receiver, String streamId) {
        if (streamId == null || streamId.isBlank()) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "stream_id is required");
        }
        return this.streamStore.find(this.settings.issuer(), streamId)
            .filter((stream) -> stream.receiver().equals(receiver))
            .orElseThrow(() -> new SsfTransmitterException(Reason.NOT_FOUND, "There is no such stream"));
    }

    /**
     * What is this transmitter's to decide about a request: whether it offers the
     * delivery method, and where it is willing to push. It calls that URL, which the
     * receiver chose: nothing but https is accepted (RFC 8935, section 5.1).
     */
    private void checkDelivery(SsfStreamRequest request) {
        SsfStreamDelivery delivery = request.delivery().orElseGet(SsfStreamDelivery::poll);
        if (!this.settings.deliveryMethods().contains(delivery.deliveryMethod())) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "delivery.method must be one of "
                    + this.settings.deliveryMethods().stream().map(SsfDeliveryMethod::uri).toList());
        }
        URI endpointUrl = delivery.endpointUrl();
        if (delivery.isPush() && (endpointUrl == null || !"https".equalsIgnoreCase(endpointUrl.getScheme())
                || endpointUrl.getHost() == null || endpointUrl.getFragment() != null)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "delivery.endpoint_url must be an https URL");
        }
    }

    private SsfStreamConfiguration configuration(String streamId, String receiver, SsfStreamRequest request) {
        SsfStreamDelivery delivery = request.delivery().orElseGet(SsfStreamDelivery::poll);
        return SsfStreamConfiguration.builder(request)
            .streamId(streamId)
            .issuer(this.settings.issuer())
            .audience(this.settings.audience(receiver))
            .eventsSupported(this.settings.eventsSupported())
            // the poll endpoint is this transmitter's, one per stream
            .delivery(delivery.isPush() ? delivery : delivery.withEndpointUrl(this.pollEndpoint.apply(streamId)))
            .build();
    }

}
