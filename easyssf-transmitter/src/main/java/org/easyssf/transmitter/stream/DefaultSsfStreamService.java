package org.easyssf.transmitter.stream;

import java.net.URI;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfProfile;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamEvent;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfTransmitterException.Reason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link SsfStreamManagementService} and the {@link SsfStreamReaderService} of a
 * transmitter: keeps the streams in a {@link SsfStreamStore} and the subjects of each in
 * a {@link SsfStreamSubjectStore}, limits what a receiver may have by its
 * {@link org.easyssf.transmitter.receiver.SsfReceiverRegistration}, and tells the
 * {@link SsfStreamDispatch dispatcher} when a stream changes.
 */
public class DefaultSsfStreamService
        implements SsfStreamManagementService, SsfStreamReaderService, SsfStreamAdministrationService {

    private static final Logger logger = LoggerFactory.getLogger(DefaultSsfStreamService.class);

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

    private final SsfStreamDispatch dispatcher;

    private final Function<String, URI> pollEndpoint;

    private final InstantSource clock;

    private final Consumer<SsfEventStream> verificationListener;

    private final SsfReceiverRegistrationStore receiverRegistrations;

    /**
     * The stream service of a transmitter, which builds it: an application gets it from
     * {@code SsfTransmitter.streamManagementService()} and {@code streamReaderService()}.
     * @param settings the settings of the transmitter
     * @param streamStore where its streams are kept
     * @param subjectStore where the subject registrations of its streams are kept
     * @param receiverRegistrations what the transmitter knows of its receivers
     * @param dispatcher gets events to the streams, and is told when one changes
     * @param pollEndpoint gives the poll endpoint of a stream, by its identifier
     * @param clock the time
     * @param verificationListener is told when a receiver asked for verification
     */
    public DefaultSsfStreamService(SsfTransmitterSettings settings, SsfStreamStore streamStore,
            SsfStreamSubjectStore subjectStore, SsfReceiverRegistrationStore receiverRegistrations,
            SsfStreamDispatch dispatcher, Function<String, URI> pollEndpoint, InstantSource clock,
            Consumer<SsfEventStream> verificationListener) {
        this.settings = settings;
        this.receiverRegistrations = receiverRegistrations;
        this.streamStore = streamStore;
        this.subjectStore = subjectStore;
        this.dispatcher = dispatcher;
        this.pollEndpoint = pollEndpoint;
        this.clock = clock;
        this.verificationListener = verificationListener;
    }

    @Override
    public SsfStreamConfiguration createStream(String receiver, SsfStreamRequest request) {
        SsfAssert.hasText(receiver, "receiver must not be empty");
        SsfAssert.notNull(request, "request must not be null");
        checkDelivery(receiver, request);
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

    @Override
    public List<SsfStreamConfiguration> getStreams(String receiver) {
        return this.streamStore.findByReceiver(this.settings.issuer(), receiver)
            .stream()
            .map(SsfEventStream::configuration)
            .toList();
    }

    @Override
    public SsfStreamConfiguration getStream(String receiver, String streamId) {
        return getEventStream(receiver, streamId).configuration();
    }

    @Override
    public SsfStreamConfiguration updateStream(String receiver, String streamId, SsfStreamRequest changes) {
        return change(receiver, streamId, changes, true);
    }

    @Override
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
            checkDelivery(receiver, supplied);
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
        this.dispatcher.streamChanged(changed);
        return changed.configuration();
    }

    @Override
    public void deleteStream(String receiver, String streamId) {
        SsfEventStream stream = getEventStream(receiver, streamId);
        this.streamStore.delete(this.settings.issuer(), stream.streamId());
        this.dispatcher.streamDeleted(stream);
        this.subjectStore.clear(this.settings.issuer(), stream.streamId());
        logger.info("Deleted stream " + stream.streamId() + " of receiver " + receiver);
    }

    @Override
    public int deleteStreams() {
        List<SsfEventStream> streams = this.streamStore.findAll(this.settings.issuer());
        streams.forEach((stream) -> deleteStream(stream.receiver(), stream.streamId()));
        return streams.size();
    }

    @Override
    public SsfStreamStatus getStatus(String receiver, String streamId) {
        return getEventStream(receiver, streamId).status();
    }

    @Override
    public SsfStreamStatus updateStatus(String receiver, String streamId, String status, String reason) {
        // asked for by the receiver, which knows of it: no stream updated event
        return setStatus(() -> getEventStream(receiver, streamId), status, reason, false).status();
    }

    /**
     * @param byTransmitter whether the transmitter changes the status by itself, which
     * the receiver is told with a stream updated event (SSF 1.0, section 8.1.5)
     */
    private SsfEventStream setStatus(Supplier<SsfEventStream> find, String status, String reason,
            boolean byTransmitter) {
        if (status == null || !STATUSES.contains(status)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "status must be one of " + STATUSES);
        }
        this.streamChangeLock.lock();
        SsfEventStream changed;
        try {
            SsfEventStream stream = find.get();
            if (byTransmitter && status.equals(stream.status().status())) {
                return stream;
            }
            changed = stream.toBuilder()
                .status(status, reason)
                .metadata(stream.metadata().withUpdatedAt(this.clock.instant()))
                .build();
            this.streamStore.save(changed);
        }
        finally {
            this.streamChangeLock.unlock();
        }
        logger.info("Stream " + changed.streamId() + " is " + status);
        // first what waits is held or dropped, then the event about it is sent: it is
        // the one event a paused or disabled stream still gets
        this.dispatcher.streamChanged(changed);
        if (byTransmitter) {
            SsfStreamEvent updated = SsfStreamEvent.updated(status, reason);
            this.dispatcher.dispatch(changed, updated.eventType(), SsfSubjectIdentifiers.opaque(changed.streamId()),
                    updated.payload());
            logger.debug("SsfStreamUpdated: sent to stream " + changed.streamId());
        }
        return changed;
    }

    // ---- what the application does with the streams

    @Override
    public List<SsfEventStream> getEventStreams() {
        return this.streamStore.findAll(this.settings.issuer());
    }

    @Override
    public Optional<SsfEventStream> findEventStream(String streamId) {
        return (streamId != null) ? this.streamStore.find(this.settings.issuer(), streamId) : Optional.empty();
    }

    private SsfEventStream existing(String streamId) {
        return findEventStream(streamId)
            .orElseThrow(() -> new SsfTransmitterException(Reason.NOT_FOUND, "The transmitter has no such stream"));
    }

    @Override
    public SsfStreamStatus updateStatus(String streamId, String status, String reason) {
        return setStatus(() -> existing(streamId), status, reason, true).status();
    }

    @Override
    public void deleteStream(String streamId) {
        SsfEventStream stream = existing(streamId);
        deleteStream(stream.receiver(), stream.streamId());
    }

    @Override
    public void sendVerification(String streamId) {
        SsfEventStream stream = existing(streamId);
        SsfStreamEvent verification = SsfStreamEvent.verification(null);
        this.dispatcher.dispatch(stream, verification.eventType(), SsfSubjectIdentifiers.opaque(stream.streamId()),
                verification.payload());
        logger.debug("SsfStreamVerification: sent to stream " + stream.streamId());
    }

    @Override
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

    @Override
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

    @Override
    public void requestVerification(String receiver, String streamId, String state) {
        SsfEventStream stream = getEventStream(receiver, streamId);
        // SSF 1.0, section 4.1.9 asks for a txn; a verification is a transaction of its
        // own
        SsfStreamEvent verification = SsfStreamEvent.verification(state);
        this.dispatcher.dispatch(stream, verification.eventType(), SsfSubjectIdentifiers.opaque(stream.streamId()),
                verification.payload());
        logger.debug("SsfStreamVerification: requested for stream " + stream.streamId());
        this.verificationListener.accept(stream);
    }

    @Override
    public SsfEventStream getEventStream(String receiver, String streamId) {
        if (streamId == null || streamId.isBlank()) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "stream_id is required");
        }
        return this.streamStore.find(this.settings.issuer(), streamId)
            .filter((stream) -> stream.receiver().equals(receiver))
            .orElseThrow(() -> new SsfTransmitterException(Reason.NOT_FOUND, "There is no such stream"));
    }

    /**
     * https, and for a transmitter on the machine of a developer plain http to a loopback
     * address as well: a receiver must not make any other transmitter call what listens
     * on its own machine without TLS.
     */
    private boolean isAcceptedScheme(URI endpointUrl) {
        if ("https".equalsIgnoreCase(endpointUrl.getScheme())) {
            return true;
        }
        return this.settings.isLocal() && "http".equalsIgnoreCase(endpointUrl.getScheme())
                && SsfUris.isLoopback(endpointUrl);
    }

    /**
     * What is this transmitter's to decide about a request: whether it offers the
     * delivery method, and where it is willing to push. It calls that URL, which the
     * receiver chose: nothing but https is accepted (RFC 8935, section 5.1).
     */
    private void checkDelivery(String receiver, SsfStreamRequest request) {
        SsfStreamDelivery delivery = request.delivery().orElseGet(SsfStreamDelivery::poll);
        // what the transmitter offers, and of that what this receiver may ask for
        Set<SsfDeliveryMethod> deliveryMethods = registration(receiver)
            .map((registration) -> registration.deliveryMethodsOutOf(this.settings.deliveryMethods()))
            .orElseGet(this.settings::deliveryMethods);
        if (!deliveryMethods.contains(delivery.deliveryMethod())) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST,
                    "delivery.method must be one of " + deliveryMethods.stream().map(SsfDeliveryMethod::uri).toList());
        }
        // the names of the drafts, for receivers of the drafts
        if (delivery.hasLegacyMethod() && !speaksLegacyProfile(receiver)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST,
                    "delivery.method must be one of " + deliveryMethods.stream().map(SsfDeliveryMethod::uri).toList());
        }
        URI endpointUrl = delivery.endpointUrl();
        if (delivery.isPush() && (endpointUrl == null || endpointUrl.getHost() == null
                || endpointUrl.getFragment() != null || !isAcceptedScheme(endpointUrl))) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "delivery.endpoint_url must be an https URL");
        }
        // of all the places it could push to, the ones this receiver may name
        if (delivery.isPush()
                && !registration(receiver).map((known) -> known.allowsPushEndpoint(endpointUrl)).orElse(true)) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST,
                    "delivery.endpoint_url is not one this receiver may use");
        }
    }

    private SsfStreamConfiguration configuration(String streamId, String receiver, SsfStreamRequest request) {
        SsfStreamDelivery delivery = request.delivery().orElseGet(SsfStreamDelivery::poll);
        Optional<SsfReceiverRegistration> registration = registration(receiver);
        return SsfStreamConfiguration.builder(request)
            .streamId(streamId)
            .issuer(this.settings.issuer())
            .audience(registration.map(SsfReceiverRegistration::audience)
                .filter((audience) -> !audience.isEmpty())
                .orElseGet(() -> this.settings.audience(receiver)))
            // of what the transmitter supports, what this receiver may get
            .eventsSupported(registration.map((known) -> known.eventsOutOf(this.settings.eventsSupported()))
                .orElseGet(this.settings::eventsSupported))
            // the poll endpoint is this transmitter's, one per stream
            .delivery(delivery.isPush() ? delivery : delivery.withEndpointUrl(this.pollEndpoint.apply(streamId)))
            .build();
    }

    /**
     * What the transmitter knows of the receiver, empty for one that is not registered
     * and gets what every receiver gets.
     */
    private Optional<SsfReceiverRegistration> registration(String receiver) {
        return this.receiverRegistrations.findByName(this.settings.issuer(), receiver);
    }

    private boolean speaksLegacyProfile(String receiver) {
        return this.settings.profiles().contains(SsfProfile.SSE_CAEP)
                && registration(receiver).map((known) -> known.profile() == SsfProfile.SSE_CAEP).orElse(false);
    }

}
