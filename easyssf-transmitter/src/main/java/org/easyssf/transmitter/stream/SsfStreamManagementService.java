package org.easyssf.transmitter.stream;

import java.util.Map;

import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamStatus;

/**
 * The stream management of a transmitter (SSF 1.0, section 8.1) without HTTP, as far as
 * it changes something: a receiver creates, updates, replaces and deletes its stream,
 * sets its status, registers subjects and asks for a verification event. Every operation
 * names the receiver that asks, and a receiver reaches its own streams only. A receiver
 * has one stream, a second one is refused. It is what needs manage access
 * ({@code ssf.manage}).
 *
 * <p>
 * {@code SsfTransmitterEndpoints} maps the requests of receivers onto it and onto the
 * {@link SsfStreamReaderService}; an application uses it to manage streams on behalf of a
 * receiver.
 *
 * @see SsfStreamReaderService
 */
public interface SsfStreamManagementService {

    /**
     * Creates the stream of a receiver (SSF 1.0, section 8.1.1.1). Without a delivery the
     * stream is polled.
     * @param request what the receiver supplies
     * @throws SsfTransmitterException if this transmitter does not offer the delivery or
     * the receiver has a stream already
     */
    SsfStreamConfiguration createStream(String receiver, SsfStreamRequest request);

    /**
     * Changes what the request names of a stream (SSF 1.0, section 8.1.1.3).
     * @param changes the members to change
     */
    SsfStreamConfiguration updateStream(String receiver, String streamId, SsfStreamRequest changes);

    /**
     * Replaces what the receiver supplied for a stream (SSF 1.0, section 8.1.1.4): what
     * the request does not name is removed.
     */
    SsfStreamConfiguration replaceStream(String receiver, String streamId, SsfStreamRequest replacement);

    /**
     * Deletes a stream (SSF 1.0, section 8.1.1.5) and what waits for it.
     * @throws SsfTransmitterException if the receiver has no such stream
     */
    void deleteStream(String receiver, String streamId);

    /**
     * Deletes every stream of the transmitter, whoever its receiver is, and what waits
     * for them: the tenant the transmitter is for leaves, and nothing of it is to stay in
     * stores it shares with others.
     * @return how many streams there were
     */
    int deleteStreams();

    /**
     * Sets the status of a stream (SSF 1.0, section 8.1.2.2). A paused stream keeps its
     * events until it is enabled again, a disabled one drops what waits and what comes
     * (section 8.1.2).
     * @param status {@code enabled}, {@code paused} or {@code disabled}
     * @param reason why, may be {@code null}
     */
    SsfStreamStatus updateStatus(String receiver, String streamId, String status, String reason);

    /**
     * Adds a subject to a stream (SSF 1.0, section 8.1.3.2). Where streams get the events
     * of the subjects they follow only ({@code default_subjects} {@code NONE}), the
     * stream follows the subject from now on. Where they get the events of every subject
     * ({@code ALL}), a subject the receiver had removed is no longer left out (section
     * 7.1).
     */
    void addSubject(String receiver, String streamId, Map<String, Object> subject);

    /**
     * Removes a subject from a stream (SSF 1.0, section 8.1.3.3): the stream does not get
     * its events any more. Where streams get the events of every subject
     * ({@code default_subjects} {@code ALL}), that is noted as an exclusion (section
     * 7.1); otherwise the stream stops following the subject, and one it did not follow
     * is ignored.
     */
    void removeSubject(String receiver, String streamId, Map<String, Object> subject);

    /**
     * Queues a verification event for a stream (SSF 1.0, section 8.1.4.2). Its subject is
     * the stream (section 8.1.4.1). A paused stream gets it when it is enabled, and a
     * disabled one gets none and the request does nothing (section 8.1.2), unless the
     * transmitter sends verification events whatever the status
     * ({@code SsfReceiverRegistration#verificationRegardlessOfStatus()}).
     * @param state the state the event echoes, may be {@code null}
     */
    void requestVerification(String receiver, String streamId, String state);

}
