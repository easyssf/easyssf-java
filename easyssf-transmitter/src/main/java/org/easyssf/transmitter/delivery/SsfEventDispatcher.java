package org.easyssf.transmitter.delivery;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

import org.easyssf.core.SsfProfile;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifier;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.delivery.push.JdkSsfSetPusher;
import org.easyssf.transmitter.delivery.push.SsfPushDelivery;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.SsfSetFactory;
import org.easyssf.transmitter.set.SsfSetSigner;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.InMemorySsfStreamSubjectStore;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamEventFilter;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfStreamSubjectStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gets an event of a transmitter to the streams it is for: decides which streams those
 * are, makes a signed SET for each of them, puts it into the queue of the stream and, for
 * a stream that is pushed to, starts the push. It owns the push delivery of its
 * transmitter, and with it the threads that push.
 *
 * <p>
 * A stream gets an event when it is not disabled, delivers the event type, is not ruled
 * out by what its receiver registered about the subject (SSF 1.0, section 8.1.3) and the
 * {@link SsfStreamEventFilter} of the application accepts it. A paused stream gets the
 * SET into its queue, where it waits.
 */
public class SsfEventDispatcher implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(SsfEventDispatcher.class);

    private final String issuer;

    private final boolean registeredSubjectsOnly;

    private final SsfSetSigner signer;

    private final SsfSetFactory setFactory;

    private final SsfStreamStore streamStore;

    private final SsfStreamSubjectStore subjectStore;

    private final SsfEventQueue eventQueue;

    private final SsfPushDelivery pushDelivery;

    private final SsfStreamEventFilter eventFilter;

    private final SsfReceiverRegistrationStore receiverRegistrations;

    /**
     * For a subclass:
     * {@code new MyDispatcher(SsfEventDispatcher.builder(issuer, signer)...)}.
     */
    protected SsfEventDispatcher(Builder builder) {
        this.issuer = builder.issuer;
        this.registeredSubjectsOnly = builder.registeredSubjectsOnly;
        this.signer = builder.signer;
        this.setFactory = builder.setFactory;
        this.streamStore = builder.streamStore;
        this.subjectStore = builder.subjectStore;
        this.eventQueue = builder.eventQueue;
        this.eventFilter = builder.eventFilter;
        this.receiverRegistrations = builder.receiverRegistrationStore;
        SsfSetPusher pusher = (builder.pusher != null) ? builder.pusher : new JdkSsfSetPusher();
        this.pushDelivery = (builder.pushExecutor != null)
                ? new SsfPushDelivery(this.streamStore, this.eventQueue, pusher, builder.pushExecutor)
                : new SsfPushDelivery(this.streamStore, this.eventQueue, pusher);
    }

    /**
     * @param issuer the issuer of the transmitter whose events are dispatched
     * @param signer signs the SETs
     */
    public static Builder builder(String issuer, SsfSetSigner signer) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(signer, "signer must not be null");
        return new Builder(issuer, signer);
    }

    /**
     * Dispatches an event to every stream of the transmitter it is for. Each gets a SET
     * of its own, with the audience of the stream; all carry one {@code txn}.
     * @param eventType the event type (alias or URI)
     * @param subject the subject of the event
     * @param payload the event payload, may be {@code null}
     * @return the {@code jti}s of the SETs that were queued, empty if the event is for no
     * stream
     */
    public List<String> dispatch(String eventType, SsfSubject subject, Map<String, Object> payload) {
        SsfAssert.hasText(eventType, "eventType must not be empty");
        SsfAssert.isTrue(subject != null && !subject.isEmpty(), "subject must not be empty");
        String resolved = SsfEventTypes.resolve(eventType);
        String txn = this.setFactory.newTransactionId();
        List<String> jtis = new ArrayList<>();
        for (SsfEventStream stream : streamsFor(resolved, subject)) {
            jtis.add(enqueue(stream, resolved, subject.raw(), payload, txn));
        }
        String alias = SsfEventTypes.aliasOf(resolved);
        logger.debug(((alias != null) ? alias : resolved) + ": queued for " + jtis.size() + " stream(s)");
        return jtis;
    }

    /**
     * Dispatches an event to one stream, whatever its receiver registered and whatever
     * the filter says: an event about the stream itself, such as a verification event
     * (SSF 1.0, section 8.1.4.1). A disabled stream gets nothing.
     * @param stream the stream
     * @param eventType the event type (alias or URI)
     * @param subjectId the subject identifier of the SET
     * @param payload the event payload, may be {@code null}
     * @return the {@code jti} of the SET that was queued, {@code null} if the stream is
     * disabled
     */
    public String dispatch(SsfEventStream stream, String eventType, Map<String, Object> subjectId,
            Map<String, Object> payload) {
        SsfAssert.notNull(stream, "stream must not be null");
        if (stream.isDisabled()) {
            return null;
        }
        return enqueue(stream, SsfEventTypes.resolve(eventType), subjectId, payload,
                this.setFactory.newTransactionId());
    }

    /**
     * Starts pushing what waits for a stream, if it is one that is pushed to and enabled:
     * after it was enabled again or its delivery changed.
     */
    public void resume(SsfEventStream stream) {
        if (stream.isPush() && stream.isEnabled()) {
            this.pushDelivery.drain(this.issuer, stream.streamId());
        }
    }

    /**
     * Drops what waits for a stream: it was deleted, or disabled, which does not keep
     * events for later (SSF 1.0, section 8.1.2).
     */
    public void discard(SsfEventStream stream) {
        this.eventQueue.clear(this.issuer, stream.streamId());
        this.pushDelivery.forget(this.issuer, stream.streamId());
    }

    /**
     * Stops pushing. What waits for delivery stays in the queue.
     */
    @Override
    public void close() {
        this.pushDelivery.close();
    }

    /**
     * The streams an event about a subject is for.
     * @param eventType the event type, as a URI
     * @param subject the subject of the event
     */
    protected List<SsfEventStream> streamsFor(String eventType, SsfSubject subject) {
        // SSF 1.0, section 7.1: a stream gets the events of the subjects it follows, or
        // of all but the ones its receiver removed; either is found from the subject
        Set<String> registered = this.subjectStore.findStreams(this.issuer, matching(subject),
                this.registeredSubjectsOnly ? SsfStreamSubjectStore.Kind.FOLLOWED
                        : SsfStreamSubjectStore.Kind.EXCLUDED);
        List<SsfEventStream> streams = new ArrayList<>();
        for (SsfEventStream stream : this.streamStore.findAll(this.issuer)) {
            if (!stream.isDisabled() && stream.configuration().eventsDelivered().contains(eventType)
                    && registered.contains(stream.streamId()) == this.registeredSubjectsOnly
                    && this.eventFilter.accepts(stream, eventType, subject)) {
                streams.add(stream);
            }
        }
        return streams;
    }

    private String enqueue(SsfEventStream stream, String eventType, Map<String, Object> subjectId,
            Map<String, Object> payload, String txn) {
        // a receiver of the drafts gets a SET of the shape it knows
        SsfProfile profile = this.receiverRegistrations.findByName(this.issuer, stream.receiver())
            .map(SsfReceiverRegistration::profile)
            .orElse(SsfProfile.SSF_1_0);
        SsfEventToken token = this.setFactory.create(profile, this.issuer, stream.configuration().audience(), eventType,
                subjectId, payload, txn);
        this.eventQueue.enqueue(this.issuer, stream.streamId(), token.jti(), this.signer.sign(token.claims()));
        resume(stream);
        return token.jti();
    }

    /**
     * The subjects a registration may be about for it to count for an event about the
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

    /**
     * Builds an {@link SsfEventDispatcher}. What it is not given keeps streams, subjects
     * and SETs in memory.
     */
    public static final class Builder {

        private final String issuer;

        private final SsfSetSigner signer;

        private boolean registeredSubjectsOnly;

        private SsfSetFactory setFactory = new SsfSetFactory();

        private SsfStreamStore streamStore = new InMemorySsfStreamStore();

        private SsfStreamSubjectStore subjectStore = new InMemorySsfStreamSubjectStore();

        private SsfEventQueue eventQueue = new InMemorySsfEventQueue();

        private SsfSetPusher pusher;

        private Executor pushExecutor;

        private SsfStreamEventFilter eventFilter = SsfStreamEventFilter.ACCEPT_ALL;

        private SsfReceiverRegistrationStore receiverRegistrationStore = new InMemorySsfReceiverRegistrationStore();

        private Builder(String issuer, SsfSetSigner signer) {
            this.issuer = issuer;
            this.signer = signer;
        }

        /**
         * @param registeredSubjectsOnly whether a stream gets the events of the subjects
         * registered with it only ({@code default_subjects} {@code NONE}); otherwise it
         * gets all but the ones its receiver removed
         */
        public Builder registeredSubjectsOnly(boolean registeredSubjectsOnly) {
            this.registeredSubjectsOnly = registeredSubjectsOnly;
            return this;
        }

        public Builder setFactory(SsfSetFactory setFactory) {
            SsfAssert.notNull(setFactory, "setFactory must not be null");
            this.setFactory = setFactory;
            return this;
        }

        public Builder streamStore(SsfStreamStore streamStore) {
            SsfAssert.notNull(streamStore, "streamStore must not be null");
            this.streamStore = streamStore;
            return this;
        }

        public Builder subjectStore(SsfStreamSubjectStore subjectStore) {
            SsfAssert.notNull(subjectStore, "subjectStore must not be null");
            this.subjectStore = subjectStore;
            return this;
        }

        public Builder eventQueue(SsfEventQueue eventQueue) {
            SsfAssert.notNull(eventQueue, "eventQueue must not be null");
            this.eventQueue = eventQueue;
            return this;
        }

        /**
         * @param pusher what pushes SETs to receivers. The default trusts the certificate
         * authorities of the JDK.
         */
        public Builder pusher(SsfSetPusher pusher) {
            SsfAssert.notNull(pusher, "pusher must not be null");
            this.pusher = pusher;
            return this;
        }

        /**
         * @param pushExecutor the executor SETs are pushed on, one virtual thread per
         * task by default. An executor that is given is not closed with the dispatcher.
         */
        public Builder pushExecutor(Executor pushExecutor) {
            SsfAssert.notNull(pushExecutor, "pushExecutor must not be null");
            this.pushExecutor = pushExecutor;
            return this;
        }

        /**
         * @param receiverRegistrationStore what is known of the receivers: the profile of
         * a receiver decides the shape of its SETs. Without it every receiver gets SETs
         * of SSF 1.0
         */
        public Builder receiverRegistrationStore(SsfReceiverRegistrationStore receiverRegistrationStore) {
            SsfAssert.notNull(receiverRegistrationStore, "receiverRegistrationStore must not be null");
            this.receiverRegistrationStore = receiverRegistrationStore;
            return this;
        }

        public Builder eventFilter(SsfStreamEventFilter eventFilter) {
            SsfAssert.notNull(eventFilter, "eventFilter must not be null");
            this.eventFilter = eventFilter;
            return this;
        }

        public SsfEventDispatcher build() {
            return new SsfEventDispatcher(this);
        }

    }

}
