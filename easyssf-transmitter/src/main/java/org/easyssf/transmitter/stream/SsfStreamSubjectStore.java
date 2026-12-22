package org.easyssf.transmitter.stream;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * Keeps which stream follows which subject: the registrations receivers make when they
 * add a subject to their stream (SSF 1.0, section 8.1.3). With {@code default_subjects}
 * {@code NONE} a stream gets the events of the subjects registered with it only, and a
 * receiver may register thousands.
 *
 * <p>
 * The store holds registrations, not subjects. Removing one says that a stream no longer
 * follows a subject; the user, device or tenant the subject identifies is not touched,
 * and need not be known to the store at all.
 *
 * <p>
 * The store is asked from the subject, not from the stream: {@link #findStreams} answers
 * which streams follow a subject, in one look-up however many streams and registrations
 * there are. That leaves the implementation free in how it keeps the relation: as a row
 * per stream and subject with an index on the subject, or at the subject itself, as an
 * identity provider does that notes at a user the streams that follow it.
 *
 * <p>
 * A subject is the JSON object the receiver sent: a subject identifier (RFC 9493) or a
 * complex subject. Two subjects are the same when they have the same members with the
 * same values, in whatever order; an implementation that stores text has to store a
 * canonical form. As with the streams, every operation names the issuer of the
 * transmitter, and a stream identifier is unique for its issuer only.
 */
public interface SsfStreamSubjectStore {

    /**
     * Registers a subject with a stream: the stream follows it from now on. A subject
     * that is registered with the stream already is not registered twice.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     * @param subject the subject as the receiver sent it
     */
    void add(String issuer, String streamId, Map<String, Object> subject);

    /**
     * Removes the registration of a subject with a stream: the stream no longer follows
     * it. Its registrations with other streams stay.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     * @param subject the subject as the receiver sent it
     * @return whether the subject was registered with the stream
     */
    boolean remove(String issuer, String streamId, Map<String, Object> subject);

    /**
     * The streams of a transmitter that follow one of the subjects. The transmitter asks
     * with every subject that would make a stream want an event: the subject of the event
     * itself and the less specific ones it matches. Each is compared as a whole, so that
     * the store never has to match subjects itself.
     * @param issuer the issuer of the transmitter
     * @param subjects the subjects to look for
     * @return the identifiers of the streams of that transmitter at least one of them is
     * registered with; empty if there is none
     */
    Set<String> findStreams(String issuer, Collection<Map<String, Object>> subjects);

    /**
     * Removes all registrations of subjects with a stream, when the stream is deleted:
     * nothing follows a subject on its behalf any more. Registrations of the same
     * subjects with other streams stay.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     */
    void clear(String issuer, String streamId);

}
