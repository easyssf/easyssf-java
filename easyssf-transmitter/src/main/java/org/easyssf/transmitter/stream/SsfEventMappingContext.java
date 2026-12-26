package org.easyssf.transmitter.stream;

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;

/**
 * For whom something is mapped: the stream and its receiver, and the event it is about.
 * An {@link SsfSubjectMapper} and an {@link SsfEventMapper} are handed one for every SET,
 * and read from it what their answer depends on: the receiver, the OAuth 2.0 client it
 * is, the event type.
 *
 * <p>
 * It also carries the subject mapper itself, as {@link #toReceiver(SsfSubject)}: whatever
 * else in an event names a subject is mapped with it, and so comes out as the same
 * identifier the receiver finds in {@code sub_id}.
 *
 * <p>
 * A context is made for one SET, or for one request of a receiver, and used by one
 * thread.
 */
public final class SsfEventMappingContext {

    private final SsfEventStream stream;

    private final String eventType;

    private final SsfSubject subject;

    private final Supplier<Optional<SsfReceiverRegistration>> registrationLookup;

    private final SsfSubjectMapper subjectMapper;

    /** looked up when it is asked for first, as most mappers never ask */
    private Optional<SsfReceiverRegistration> registration;

    private SsfEventMappingContext(SsfEventStream stream, String eventType, SsfSubject subject,
            Supplier<Optional<SsfReceiverRegistration>> registrationLookup, SsfSubjectMapper subjectMapper) {
        this.stream = stream;
        this.eventType = eventType;
        this.subject = subject;
        this.registrationLookup = registrationLookup;
        this.subjectMapper = subjectMapper;
    }

    /**
     * @param stream the stream something is mapped for
     * @param eventType the event type as a URI; {@code null} outside of an event
     * @param subject the subject of the event as the application published it;
     * {@code null} outside of an event
     * @param registrationLookup finds the registration of the receiver of the stream
     * @param subjectMapper maps the subjects {@link #toReceiver(SsfSubject)} is asked for
     */
    public static SsfEventMappingContext of(SsfEventStream stream, String eventType, SsfSubject subject,
            Supplier<Optional<SsfReceiverRegistration>> registrationLookup, SsfSubjectMapper subjectMapper) {
        SsfAssert.notNull(stream, "stream must not be null");
        SsfAssert.notNull(registrationLookup, "registrationLookup must not be null");
        SsfAssert.notNull(subjectMapper, "subjectMapper must not be null");
        return new SsfEventMappingContext(stream, eventType, subject, registrationLookup, subjectMapper);
    }

    /**
     * @return the stream, with its configuration
     */
    public SsfEventStream stream() {
        return this.stream;
    }

    /**
     * @return the name of the receiver of the stream
     */
    public String receiver() {
        return this.stream.receiver();
    }

    /**
     * @return what the transmitter knows of the receiver, with the attributes the
     * application keeps with it; empty for a receiver that is not registered
     */
    public Optional<SsfReceiverRegistration> receiverRegistration() {
        if (this.registration == null) {
            Optional<SsfReceiverRegistration> found = this.registrationLookup.get();
            this.registration = (found != null) ? found : Optional.empty();
        }
        return this.registration;
    }

    /**
     * The OAuth 2.0 client the receiver is. An identity provider that gives its clients
     * pairwise subject identifiers (OpenID Connect Core 1.0, section 8.1) computes the
     * identifier of a SET for this client, so that the receiver finds in its SETs the
     * {@code sub} it finds in its ID tokens.
     * @return the client id of the registration of the receiver; empty for a receiver
     * that is not registered or has no client
     */
    public Optional<String> clientId() {
        return receiverRegistration().flatMap(SsfReceiverRegistration::clientId);
    }

    /**
     * @return the type of the event that is mapped, as a URI; {@code null} when a
     * receiver names a subject to add to or remove from its stream, which is about no
     * event
     */
    public String eventType() {
        return this.eventType;
    }

    /**
     * @return the subject of the event that is mapped, as the application published it;
     * {@code null} outside of an event
     */
    public SsfSubject subject() {
        return this.subject;
    }

    /**
     * Maps another subject than the one of the event for the receiver, with the subject
     * mapper of the transmitter: a subject inside the payload of an event.
     * @param other a subject as the application knows it
     * @return the subject identifier for the receiver; {@code null} or empty if the
     * receiver is not to hear about that subject
     */
    public Map<String, Object> toReceiver(SsfSubject other) {
        SsfAssert.notNull(other, "subject must not be null");
        return this.subjectMapper.toReceiver(this, other);
    }

    /**
     * Maps another subject than the one of the event for the receiver, see
     * {@link #toReceiver(SsfSubject)}.
     * @param other a subject identifier as the application knows it (RFC 9493, or a
     * complex subject)
     * @return the subject identifier for the receiver; {@code null} or empty if the
     * receiver is not to hear about that subject
     */
    public Map<String, Object> toReceiver(Map<String, Object> other) {
        SsfAssert.notNull(other, "subject must not be null");
        return toReceiver(SsfSubject.from(other));
    }

    @Override
    public String toString() {
        return "SsfEventMappingContext[stream=" + this.stream.streamId() + ", receiver=" + receiver() + ", eventType="
                + this.eventType + "]";
    }

}
