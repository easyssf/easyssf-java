package org.easyssf.transmitter.stream;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * Keeps what receivers said about subjects on their streams (SSF 1.0, section 8.1.3): the
 * registrations they make by adding and removing subjects. A registration is of one of
 * two {@link Kind kinds}. Where a stream gets the events of the subjects it follows only
 * ({@code default_subjects} {@code NONE}), a receiver registers the subjects to follow,
 * of which there may be thousands. Where a stream gets the events of every subject
 * ({@code ALL}), a receiver registers the ones to leave out.
 *
 * <p>
 * The store holds registrations, not subjects. Removing one says that a stream no longer
 * follows or leaves out a subject; the user, device or tenant the subject identifies is
 * not touched, and need not be known to the store at all.
 *
 * <p>
 * The store is asked from the subject, not from the stream: {@link #findStreams} answers
 * which streams follow or leave out a subject, in one look-up however many streams and
 * registrations there are. That leaves the implementation free in how it keeps the
 * relation: as a row per stream and subject with an index on the subject, or at the
 * subject itself, as an identity provider does that notes at a user the streams that
 * follow it.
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
     * What a registration of a subject with a stream says.
     */
    enum Kind {

        /**
         * The stream gets the events of the subject. Registered when a receiver adds a
         * subject to a stream that gets nothing by default (SSF 1.0, section 8.1.3.2).
         */
        FOLLOWED,

        /**
         * The stream does not get the events of the subject. Registered when a receiver
         * removes a subject from a stream that gets everything by default (SSF 1.0,
         * section 7.1, {@code default_subjects}).
         */
        EXCLUDED

    }

    /**
     * Registers a subject with a stream. A subject has one registration with a stream at
     * most: this one takes the place of another kind, and one that is there already is
     * not registered twice.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     * @param subject the subject as the receiver sent it
     * @param kind whether the stream follows the subject or leaves it out
     */
    void register(String issuer, String streamId, Map<String, Object> subject, Kind kind);

    /**
     * Removes the registration of a subject with a stream, of whichever kind. Its
     * registrations with other streams stay.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     * @param subject the subject as the receiver sent it
     * @return whether the subject was registered with the stream
     */
    boolean unregister(String issuer, String streamId, Map<String, Object> subject);

    /**
     * The streams of a transmitter one of the subjects is registered with. The
     * transmitter asks with every subject that a registration may be about for it to
     * count for an event: the subject of the event itself and the less specific ones it
     * matches. Each is compared as a whole, so that the store never has to match subjects
     * itself.
     * @param issuer the issuer of the transmitter
     * @param subjects the subjects to look for
     * @param kind the kind of registration to look for
     * @return the identifiers of the streams of that transmitter at least one of the
     * subjects is registered with in that way; empty if there is none
     */
    Set<String> findStreams(String issuer, Collection<Map<String, Object>> subjects, Kind kind);

    /**
     * Removes all registrations of subjects with a stream, when the stream is deleted:
     * nothing follows or leaves out a subject on its behalf any more. Registrations of
     * the same subjects with other streams stay.
     * @param issuer the issuer of the transmitter the stream belongs to
     * @param streamId the identifier of the stream ({@code stream_id})
     */
    void clear(String issuer, String streamId);

}
