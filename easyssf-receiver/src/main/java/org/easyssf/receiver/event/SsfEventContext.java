package org.easyssf.receiver.event;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.caep.SsfCaepEventKind;
import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.event.SsfEventTimestamps;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfGenericEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.risc.SsfRiscEvent;
import org.easyssf.core.risc.SsfRiscEventKind;
import org.easyssf.core.scim.SsfScimEvent;
import org.easyssf.core.scim.SsfScimOperation;
import org.easyssf.core.scim.SsfScimSubject;
import org.easyssf.core.stream.SsfStreamEvent;
import org.easyssf.core.support.SsfAssert;

/**
 * A verified {@link SsfEventToken} together with convenient, alias-aware access to its
 * events and subjects. Passed to every {@link SsfEventHandler}.
 */
public final class SsfEventContext {

    private final SsfEventToken eventToken;

    private final Set<String> subjectIssuers;

    /** the events as the types of their families, made when first asked for */
    private volatile List<SsfEvent> events;

    /**
     * A SET of a transmitter that is responsible for its own issuer only.
     */
    public SsfEventContext(SsfEventToken eventToken) {
        this(eventToken, List.of());
    }

    /**
     * @param eventToken the verified SET
     * @param subjectIssuers the issuers the transmitter of the SET is responsible for
     * besides its own, see {@link #subjectIssuers()}
     */
    public SsfEventContext(SsfEventToken eventToken, Collection<String> subjectIssuers) {
        this.eventToken = eventToken;
        Set<String> issuers = new LinkedHashSet<>();
        if (eventToken != null && eventToken.iss() != null) {
            issuers.add(eventToken.iss());
        }
        if (subjectIssuers != null) {
            subjectIssuers.stream().filter((issuer) -> issuer != null && !issuer.isBlank()).forEach(issuers::add);
        }
        this.subjectIssuers = Collections.unmodifiableSet(issuers);
    }

    public SsfEventToken eventToken() {
        return this.eventToken;
    }

    /**
     * The key for making the side effects of a handler idempotent, the issuer and
     * {@code jti} of the SET: a SET is handled at least once, not exactly once (see
     * {@link SsfEventHandler}).
     */
    public String idempotencyKey() {
        return this.eventToken.idempotencyKey();
    }

    /**
     * The issuers the transmitter of the SET is responsible for: its own, the {@code iss}
     * of the SET, and those the receiver was told it may name subjects of. A handler acts
     * on the users, sessions and tokens of these issuers only, whatever the subject of
     * the event names: the signature of a SET proves who sent it, not that the sender is
     * responsible for the subject. With several transmitters, the identity providers of
     * the tenants of an application for instance, this keeps one from ending the sessions
     * of the users of another.
     * @return the issuers, the one of the SET first
     */
    public Set<String> subjectIssuers() {
        return this.subjectIssuers;
    }

    /**
     * The event type URIs contained in the SET.
     */
    public Set<String> eventTypes() {
        return Collections.unmodifiableSet(this.eventToken.events().keySet());
    }

    /**
     * The events of the SET, each as the type of its family: {@link SsfCaepEvent},
     * {@link SsfRiscEvent}, {@link SsfScimEvent}, {@link SsfStreamEvent} for the events
     * about the stream itself, and {@link SsfGenericEvent} for an event type that has no
     * model here. An event knows its type, alias and payload, and has the accessors of
     * its family; its subject is {@link #subjectFor(String)} of its type.
     * @return the events in the order of the SET, which is one event in most cases
     */
    public List<SsfEvent> events() {
        List<SsfEvent> events = this.events;
        if (events == null) {
            // every event once, and the families one after another until one knows it:
            // most SETs carry one event
            List<SsfEvent> all = new ArrayList<>(this.eventToken.events().size());
            this.eventToken.events().forEach((eventType, payload) -> all.add(typed(eventType, payload)));
            events = List.copyOf(all);
            this.events = events;
        }
        return events;
    }

    /**
     * The types {@link #typed} makes events of, for whatever is asked for the events of a
     * type and has to tell a type that never comes.
     */
    static final List<Class<? extends SsfEvent>> EVENT_TYPES = List.of(SsfCaepEvent.class, SsfRiscEvent.class,
            SsfScimEvent.class, SsfStreamEvent.class, SsfGenericEvent.class);

    /**
     * An event of the SET as the type of its family, or as a generic event if no family
     * has its type.
     */
    @SuppressWarnings("unchecked")
    private SsfEvent typed(String eventType, Object value) {
        Map<String, Object> payload = (value instanceof Map<?, ?> map) ? (Map<String, Object>) map : Map.of();
        SsfCaepEventKind caep = SsfCaepEventKind.of(eventType);
        if (caep != null) {
            return new SsfCaepEvent(eventType, caep, payload);
        }
        SsfRiscEventKind risc = SsfRiscEventKind.of(eventType);
        if (risc != null) {
            return new SsfRiscEvent(eventType, risc, payload);
        }
        SsfScimOperation scim = SsfScimOperation.of(eventType);
        if (scim != null) {
            return new SsfScimEvent(eventType, scim, SsfScimSubject.from(subject()), payload);
        }
        if (SsfEventTypes.SSF_STREAM_VERIFICATION.equals(eventType)
                || SsfEventTypes.SSF_STREAM_UPDATED.equals(eventType)) {
            return new SsfStreamEvent(eventType, payload);
        }
        return new SsfGenericEvent(eventType, payload);
    }

    /**
     * The events of the SET that are of a type: {@code events(SsfCaepEvent.class)} for
     * the CAEP events.
     * @param type the type of the events, a family or {@link SsfEvent} for all
     * @return the events of that type in the order of the SET, empty if there is none
     */
    public <T extends SsfEvent> List<T> events(Class<T> type) {
        SsfAssert.notNull(type, "type must not be null");
        return events().stream().filter(type::isInstance).map(type::cast).toList();
    }

    /**
     * Whether the SET contains an event of the given type.
     * @param aliasOrUri an alias such as {@code CaepSessionRevoked} or an event type URI
     * @see SsfEventTypes
     */
    public boolean hasEvent(String aliasOrUri) {
        return aliasOrUri != null && this.eventToken.events().containsKey(SsfEventTypes.resolve(aliasOrUri));
    }

    /**
     * The payload of the event of the given type.
     * @param aliasOrUri an alias such as {@code CaepSessionRevoked} or an event type URI
     * @return the payload, or {@code null} if the SET has no such event or its payload is
     * not a JSON object
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> eventFor(String aliasOrUri) {
        if (aliasOrUri == null) {
            return null;
        }
        Object payload = this.eventToken.events().get(SsfEventTypes.resolve(aliasOrUri));
        return (payload instanceof Map<?, ?> map) ? (Map<String, Object>) map : null;
    }

    /**
     * The subject of the SET, taken from its top-level {@code sub_id} claim.
     * @return the subject, {@link SsfSubject#isEmpty() empty} if the SET has none
     */
    public SsfSubject subject() {
        return SsfSubject.from(this.eventToken.subjectId());
    }

    /**
     * The subject of the event of the given type: the top-level {@code sub_id} claim of
     * the SET or, for transmitters following earlier SSF drafts, the {@code subject}
     * member of the event payload. SETs without the top-level claim reach a handler only
     * in the {@code LEGACY} subject compatibility mode of the verifier.
     */
    @SuppressWarnings("unchecked")
    public SsfSubject subjectFor(String aliasOrUri) {
        SsfSubject subject = subject();
        if (!subject.isEmpty()) {
            return subject;
        }
        Map<String, Object> event = eventFor(aliasOrUri);
        if (event != null && event.get("subject") instanceof Map<?, ?> legacySubject) {
            return SsfSubject.from((Map<String, Object>) legacySubject);
        }
        return subject;
    }

    /**
     * The time the event of the given type occurred: its {@code event_timestamp} or, if
     * absent, the time the SET was issued.
     */
    public Instant eventTimestamp(String aliasOrUri) {
        Map<String, Object> event = eventFor(aliasOrUri);
        Instant timestamp = (event != null) ? SsfEventTimestamps.from(event.get("event_timestamp")) : null;
        return (timestamp != null) ? timestamp : this.eventToken.iat();
    }

}
