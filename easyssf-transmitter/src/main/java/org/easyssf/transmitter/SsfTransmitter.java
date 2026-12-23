package org.easyssf.transmitter;

import java.net.URI;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.core.risc.SsfRiscEvent;
import org.easyssf.core.scim.SsfScimEvent;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifier;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.SsfTransmitterException.Reason;
import org.easyssf.transmitter.delivery.InMemorySsfEventQueue;
import org.easyssf.transmitter.delivery.JdkSsfSetPusher;
import org.easyssf.transmitter.delivery.SsfEventQueue;
import org.easyssf.transmitter.delivery.SsfPushDelivery;
import org.easyssf.transmitter.delivery.SsfSetPusher;
import org.easyssf.transmitter.metadata.SsfTransmitterMetadataProvider;
import org.easyssf.transmitter.set.SsfSetFactory;
import org.easyssf.transmitter.set.SsfSetSigner;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.InMemorySsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamMetadata;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A minimal SSF transmitter (SSF 1.0): an application {@link #publish publishes} security
 * events, receivers manage their stream (section 8.1) and get the events as signed SETs,
 * polled (RFC 8936) or pushed (RFC 8935).
 *
 * <p>
 * The methods that take a {@code receiver} are the operations of the stream management
 * API without HTTP; {@code SsfTransmitterEndpoints} maps requests onto them and says
 * where the endpoints are. A receiver has one stream, a second one is refused. Streams
 * and the SETs that wait for delivery are kept in memory unless another
 * {@link #setStreamStore store}, {@link #setSubjectStore subject store} and
 * {@link #setEventQueue queue} are set.
 *
 * <p>
 * A transmitter is one issuer. An application with tenants has one per tenant, see
 * {@link SsfTransmitters}; they may share their store, queue and pusher, as everything a
 * transmitter keeps there is kept for its issuer.
 */
public class SsfTransmitter implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(SsfTransmitter.class);

    private static final Set<String> STATUSES = Set.of(SsfStreamStatus.ENABLED, SsfStreamStatus.PAUSED,
            SsfStreamStatus.DISABLED);

    private final SsfTransmitterMetadataProvider metadataProvider;

    private final String issuer;

    private final SsfSetSigner signer;

    /**
     * creating a stream reads and writes the store; a lock rather than synchronized,
     * which pins virtual threads before JDK 24
     */
    private final ReentrantLock streams = new ReentrantLock();

    private SsfStreamStore streamStore = new InMemorySsfStreamStore();

    private SsfStreamSubjectStore subjectStore = new InMemorySsfStreamSubjectStore();

    private SsfEventQueue eventQueue = new InMemorySsfEventQueue();

    private SsfSetPusher pusher = new JdkSsfSetPusher();

    private SsfSetFactory setFactory = new SsfSetFactory();

    private InstantSource clock = InstantSource.system();

    /** the executor this transmitter created and closes, {@code null} if one was set */
    private ExecutorService ownExecutor = Executors.newVirtualThreadPerTaskExecutor();

    private Executor pushExecutor = this.ownExecutor;

    private SsfPushDelivery pushDelivery;

    private List<String> eventsSupported = SsfEventTypes.aliases()
        .values()
        .stream()
        .filter((eventType) -> !eventType.startsWith(SsfEventTypes.SSF_STREAM_VERIFICATION)
                && !eventType.startsWith(SsfEventTypes.SSF_STREAM_UPDATED))
        .distinct()
        .toList();

    private Function<String, List<String>> audience = List::of;

    private int maxPollEvents = 100;

    private Consumer<SsfEventStream> verificationListener = (stream) -> {
    };

    /**
     * @param metadataProvider provides the metadata the transmitter publishes and acts
     * by: the delivery methods it offers and the subjects a stream gets by default. Its
     * issuer does not change.
     * @param signer signs the SETs
     */
    public SsfTransmitter(SsfTransmitterMetadataProvider metadataProvider, SsfSetSigner signer) {
        SsfAssert.notNull(metadataProvider, "metadataProvider must not be null");
        SsfAssert.notNull(signer, "signer must not be null");
        this.metadataProvider = metadataProvider;
        this.issuer = metadataProvider.getMetadata().issuer();
        SsfAssert.hasText(this.issuer, "the metadata must have an issuer");
        this.signer = signer;
        wire();
    }

    private void wire() {
        this.pushDelivery = new SsfPushDelivery(this.streamStore, this.eventQueue, this.pusher, this.pushExecutor);
    }

    public void setStreamStore(SsfStreamStore streamStore) {
        SsfAssert.notNull(streamStore, "streamStore must not be null");
        this.streamStore = streamStore;
        wire();
    }

    /**
     * Sets where it is kept which stream follows which subject, in memory by default.
     */
    public void setSubjectStore(SsfStreamSubjectStore subjectStore) {
        SsfAssert.notNull(subjectStore, "subjectStore must not be null");
        this.subjectStore = subjectStore;
    }

    public void setEventQueue(SsfEventQueue eventQueue) {
        SsfAssert.notNull(eventQueue, "eventQueue must not be null");
        this.eventQueue = eventQueue;
        wire();
    }

    /**
     * Sets what pushes SETs to receivers. The default trusts the certificate authorities
     * of the JDK.
     */
    public void setPusher(SsfSetPusher pusher) {
        SsfAssert.notNull(pusher, "pusher must not be null");
        this.pusher = pusher;
        wire();
    }

    /**
     * Sets the clock the transmitter notes at a stream when it was created and changed.
     */
    public void setClock(InstantSource clock) {
        SsfAssert.notNull(clock, "clock must not be null");
        this.clock = clock;
    }

    public void setSetFactory(SsfSetFactory setFactory) {
        SsfAssert.notNull(setFactory, "setFactory must not be null");
        this.setFactory = setFactory;
    }

    /**
     * Sets the executor SETs are pushed on, one virtual thread per task by default. An
     * executor that is set is not closed with the transmitter.
     */
    public void setPushExecutor(Executor pushExecutor) {
        SsfAssert.notNull(pushExecutor, "pushExecutor must not be null");
        if (this.ownExecutor != null) {
            this.ownExecutor.shutdown();
            this.ownExecutor = null;
        }
        this.pushExecutor = pushExecutor;
        wire();
    }

    /**
     * Sets the event types this transmitter can send (alias or URI), the
     * {@code events_supported} of its streams. By default every CAEP, RISC and SCIM event
     * type that {@link SsfEventTypes} knows.
     */
    public void setEventsSupported(Collection<String> eventsSupported) {
        SsfAssert.notEmpty(eventsSupported, "eventsSupported must not be empty");
        this.eventsSupported = eventsSupported.stream().map(SsfEventTypes::resolve).distinct().toList();
    }

    /**
     * Sets what gives the audiences of the SETs for a receiver, the {@code aud} of its
     * stream. By default the name of the receiver.
     */
    public void setAudience(Function<String, List<String>> audience) {
        SsfAssert.notNull(audience, "audience must not be null");
        this.audience = audience;
    }

    /**
     * Sets how many SETs a poll response holds at most, 100 by default.
     */
    public void setMaxPollEvents(int maxPollEvents) {
        SsfAssert.isTrue(maxPollEvents > 0, "maxPollEvents must be positive");
        this.maxPollEvents = maxPollEvents;
    }

    /**
     * Sets what is told when a receiver asked for a verification event, after the event
     * was queued.
     */
    public void setVerificationListener(Consumer<SsfEventStream> verificationListener) {
        SsfAssert.notNull(verificationListener, "verificationListener must not be null");
        this.verificationListener = verificationListener;
    }

    public String getIssuer() {
        return this.issuer;
    }

    /**
     * The transmitter configuration metadata (SSF 1.0, section 7.1), published at
     * {@code /.well-known/ssf-configuration} followed by the path of the issuer.
     */
    public SsfTransmitterMetadata metadata() {
        return this.metadataProvider.getMetadata();
    }

    /**
     * The JWK Set receivers verify the SETs with.
     */
    public Map<String, Object> jwkSet() {
        return this.signer.jwkSet();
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
        this.streams.lock();
        try {
            if (!this.streamStore.findByReceiver(this.issuer, receiver).isEmpty()) {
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
            this.streams.unlock();
        }
    }

    /**
     * The streams of a receiver (SSF 1.0, section 8.1.1.2).
     */
    public List<SsfStreamConfiguration> getStreams(String receiver) {
        return this.streamStore.findByReceiver(this.issuer, receiver)
            .stream()
            .map(SsfEventStream::configuration)
            .toList();
    }

    /**
     * @throws SsfTransmitterException if the receiver has no such stream
     */
    public SsfStreamConfiguration getStream(String receiver, String streamId) {
        return stream(receiver, streamId).configuration();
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
        this.streams.lock();
        SsfEventStream changed;
        try {
            SsfEventStream stream = stream(receiver, streamId);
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
            this.streams.unlock();
        }
        logger.info((merge ? "Updated" : "Replaced") + " stream " + changed.streamId());
        pushIfDue(changed);
        return changed.configuration();
    }

    /**
     * Deletes a stream (SSF 1.0, section 8.1.1.5) and what waits for it.
     * @throws SsfTransmitterException if the receiver has no such stream
     */
    public void deleteStream(String receiver, String streamId) {
        SsfEventStream stream = stream(receiver, streamId);
        this.streamStore.delete(this.issuer, stream.streamId());
        this.eventQueue.clear(this.issuer, stream.streamId());
        this.subjectStore.clear(this.issuer, stream.streamId());
        this.pushDelivery.forget(this.issuer, stream.streamId());
        logger.info("Deleted stream " + stream.streamId() + " of receiver " + receiver);
    }

    /**
     * The status of a stream (SSF 1.0, section 8.1.2.1).
     */
    public SsfStreamStatus getStatus(String receiver, String streamId) {
        return stream(receiver, streamId).status();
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
        this.streams.lock();
        SsfEventStream changed;
        try {
            SsfEventStream stream = stream(receiver, streamId);
            changed = stream.toBuilder()
                .status(status, reason)
                .metadata(stream.metadata().withUpdatedAt(this.clock.instant()))
                .build();
            this.streamStore.save(changed);
        }
        finally {
            this.streams.unlock();
        }
        if (changed.isDisabled()) {
            this.eventQueue.clear(this.issuer, changed.streamId());
        }
        logger.info("Stream " + changed.streamId() + " is " + status);
        pushIfDue(changed);
        return changed.status();
    }

    /**
     * Adds a subject to a stream (SSF 1.0, section 8.1.3.2). Subjects only matter with
     * {@code default_subjects} {@code NONE} in the metadata.
     */
    public void addSubject(String receiver, String streamId, Map<String, Object> subject) {
        checkSubject(subject);
        this.subjectStore.add(this.issuer, stream(receiver, streamId).streamId(), subject);
    }

    /**
     * Removes a subject from a stream (SSF 1.0, section 8.1.3.3); one that was not added
     * is ignored.
     */
    public void removeSubject(String receiver, String streamId, Map<String, Object> subject) {
        checkSubject(subject);
        this.subjectStore.remove(this.issuer, stream(receiver, streamId).streamId(), subject);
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
        SsfEventStream stream = stream(receiver, streamId);
        if (!stream.isDisabled()) {
            Map<String, Object> payload = (state != null) ? Map.of("state", state) : Map.of();
            // SSF 1.0, section 4.1.9: a transmitter should set txn, here for a
            // transaction of its own
            deliver(stream, SsfEventTypes.SSF_STREAM_VERIFICATION, SsfSubjectIdentifiers.opaque(stream.streamId()),
                    payload, UUID.randomUUID().toString());
        }
        logger.debug("SsfStreamVerification: requested for stream " + stream.streamId());
        this.verificationListener.accept(stream);
    }

    /**
     * Answers a poll request (RFC 8936, section 2.2): removes what the receiver
     * acknowledges or reports as erroneous, and returns what waits. The answer is
     * immediate, also for {@code returnImmediately: false}: long polling is optional
     * (section 2.2), and this transmitter does not hold requests. A paused or disabled
     * stream returns nothing.
     * @param request the poll request: {@code maxEvents}, {@code returnImmediately},
     * {@code ack}, {@code setErrs}
     * @return the poll response: {@code sets} and {@code moreAvailable}
     */
    public Map<String, Object> poll(String receiver, String streamId, Map<String, Object> request) {
        SsfEventStream stream = stream(receiver, streamId);
        if (stream.isPush()) {
            throw new SsfTransmitterException(Reason.NOT_FOUND, "The stream is not polled");
        }
        Map<String, Object> poll = (request != null) ? request : Map.of();
        List<String> acknowledged = strings(poll.get("ack"), "ack");
        if (!acknowledged.isEmpty()) {
            this.eventQueue.acknowledge(this.issuer, stream.streamId(), acknowledged);
        }
        if (poll.get("setErrs") != null) {
            if (!(poll.get("setErrs") instanceof Map<?, ?> errors)) {
                throw new SsfTransmitterException(Reason.INVALID_REQUEST, "setErrs must be an object");
            }
            // the receiver would report the same error for the same SET again
            errors.forEach((jti, error) -> logger.warn("The receiver of stream " + stream.streamId()
                    + " reported an error for SET " + jti + ": " + error + "; it is not sent again"));
            this.eventQueue.acknowledge(this.issuer, stream.streamId(),
                    errors.keySet().stream().map(String::valueOf).toList());
        }
        int maxEvents = this.maxPollEvents;
        if (poll.get("maxEvents") != null) {
            if (!(poll.get("maxEvents") instanceof Number number) || number.intValue() < 0) {
                throw new SsfTransmitterException(Reason.INVALID_REQUEST, "maxEvents must not be negative");
            }
            maxEvents = Math.min(number.intValue(), this.maxPollEvents);
        }
        Map<String, String> sets = stream.isEnabled() ? this.eventQueue.peek(this.issuer, stream.streamId(), maxEvents)
                : Map.of();
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("sets", sets);
        response.put("moreAvailable",
                stream.isEnabled() && this.eventQueue.size(this.issuer, stream.streamId()) > sets.size());
        return response;
    }

    /**
     * Publishes a CAEP event.
     * @see #publish(String, SsfSubject, Map)
     */
    public List<String> publish(SsfCaepEvent event, SsfSubject subject) {
        SsfAssert.notNull(event, "event must not be null");
        return publish(event.eventType(), subject, event.payload());
    }

    /**
     * Publishes a RISC event.
     * @see #publish(String, SsfSubject, Map)
     */
    public List<String> publish(SsfRiscEvent event, SsfSubject subject) {
        SsfAssert.notNull(event, "event must not be null");
        return publish(event.eventType(), subject, event.payload());
    }

    /**
     * Publishes a SCIM event (RFC 9967); its subject is the SCIM subject of the event.
     * @see #publish(String, SsfSubject, Map)
     */
    public List<String> publish(SsfScimEvent event) {
        SsfAssert.notNull(event, "event must not be null");
        SsfAssert.notNull(event.subject(), "the event must have a subject");
        return publish(event.eventType(), SsfSubject.from(event.subject().claims()), event.payload());
    }

    /**
     * Publishes an event: every stream that delivers the event type and wants the subject
     * gets a SET of its own, with the audience of the stream and a common {@code txn}. A
     * paused stream keeps it for later, a disabled one does not get it.
     * @param eventType the event type (alias or URI)
     * @param subject the subject of the event
     * @param payload the event payload, may be {@code null}
     * @return the {@code jti}s of the SETs that were queued, empty if no stream wants the
     * event
     */
    public List<String> publish(String eventType, SsfSubject subject, Map<String, Object> payload) {
        SsfAssert.hasText(eventType, "eventType must not be empty");
        SsfAssert.isTrue(subject != null && !subject.isEmpty(), "subject must not be empty");
        String resolved = SsfEventTypes.resolve(eventType);
        String txn = UUID.randomUUID().toString();
        List<String> jtis = new ArrayList<>();
        // SSF 1.0, section 7.1: a transmitter that does not say delivers for all
        // subjects;
        // otherwise the streams that were given the subject, found from the subject
        Set<String> following = SsfTransmitterMetadataProvider.DEFAULT_SUBJECTS_NONE.equals(
                metadata().defaultSubjects()) ? this.subjectStore.findStreams(this.issuer, matching(subject)) : null;
        for (SsfEventStream stream : this.streamStore.findAll(this.issuer)) {
            if (stream.isDisabled() || !stream.configuration().eventsDelivered().contains(resolved)
                    || (following != null && !following.contains(stream.streamId()))) {
                continue;
            }
            jtis.add(deliver(stream, resolved, subject.raw(), payload, txn));
        }
        String alias = SsfEventTypes.aliasOf(resolved);
        logger.debug(((alias != null) ? alias : resolved) + ": queued for " + jtis.size() + " stream(s)");
        return jtis;
    }

    private String deliver(SsfEventStream stream, String eventType, Map<String, Object> subjectId,
            Map<String, Object> payload, String txn) {
        SsfEventToken token = this.setFactory.create(this.issuer, stream.configuration().audience(), eventType,
                subjectId, payload, txn);
        this.eventQueue.enqueue(this.issuer, stream.streamId(), token.jti(), this.signer.sign(token.claims()));
        pushIfDue(stream);
        return token.jti();
    }

    private void pushIfDue(SsfEventStream stream) {
        if (stream.isPush() && stream.isEnabled()) {
            this.pushDelivery.drain(this.issuer, stream.streamId());
        }
    }

    /**
     * The subjects a stream may have been given that make it want an event about the
     * given one, a simplified subject matching (SSF 1.0, section 8.1.3.1): the subject
     * itself, each member of a complex subject by itself, and every complex subject made
     * of some of its members, as members a stream's subject leaves out match anything.
     * The store is asked for these as they are, so that it never has to compare: a
     * complex subject has seven members at most, which makes 127 combinations.
     */
    static List<Map<String, Object>> matching(SsfSubject subject) {
        List<Map<String, Object>> matching = new ArrayList<>();
        matching.add(subject.raw());
        List<Map.Entry<String, SsfSubjectIdentifier>> members = List.copyOf(subject.members().entrySet());
        for (int combination = 1; combination < (1 << members.size()); combination++) {
            Map<String, Map<String, Object>> chosen = new LinkedHashMap<>();
            for (int member = 0; member < members.size(); member++) {
                if ((combination & (1 << member)) != 0) {
                    chosen.put(members.get(member).getKey(), members.get(member).getValue().claims());
                }
            }
            if (chosen.size() == 1) {
                matching.add(chosen.values().iterator().next());
            }
            matching.add(SsfSubjectIdentifiers.complex(chosen));
        }
        return matching;
    }

    private SsfEventStream stream(String receiver, String streamId) {
        if (streamId == null || streamId.isBlank()) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "stream_id is required");
        }
        return this.streamStore.find(this.issuer, streamId)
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
        List<String> offered = metadata().deliveryMethodsSupported();
        if (!offered.contains(delivery.method())) {
            throw new SsfTransmitterException(Reason.INVALID_REQUEST, "delivery.method must be one of " + offered);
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
            .issuer(this.issuer)
            .audience(this.audience.apply(receiver))
            .eventsSupported(this.eventsSupported)
            // the poll endpoint is this transmitter's, one per stream
            .delivery(delivery.isPush() ? delivery
                    : delivery.withEndpointUrl(this.metadataProvider.getPollEndpoint(streamId)))
            .build();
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

    /**
     * Stops pushing. What waits for delivery stays in the queue.
     */
    @Override
    public void close() {
        if (this.ownExecutor != null) {
            this.ownExecutor.shutdown();
        }
    }

}
