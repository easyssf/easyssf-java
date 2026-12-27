package org.easyssf.transmitter.stream;

import java.util.List;
import java.util.Optional;

import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;

/**
 * What the application itself does with the streams of a transmitter, as opposed to what
 * a receiver does with its own through the stream management API: look at all of them,
 * pause, disable and enable one, delete one, have one verified. This is for whoever
 * operates the transmitter, an administration console or a job; it is not behind the
 * endpoints and asks for no receiver. Who may call it is asked of the
 * {@link SsfTransmitterAuthorizer} of the transmitter.
 *
 * <p>
 * A status the transmitter changes by itself is told to the receiver with a stream
 * updated event (SSF 1.0, section 8.1.5), which this does. The event reaches the receiver
 * of a stream that was paused or disabled by it as well: it is the one event such a
 * stream still gets.
 */
public interface SsfStreamAdministrationService {

    /**
     * @param service what does the work
     * @param issuer the issuer of the transmitter
     * @param authorizer says whether the caller may do an operation
     * @return a service that asks the authorizer before each operation, with the receiver
     * of the stream where the operation is about one stream
     */
    static SsfStreamAdministrationService authorized(SsfStreamAdministrationService service, String issuer,
            SsfTransmitterAuthorizer authorizer) {
        SsfAssert.notNull(service, "service must not be null");
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(authorizer, "authorizer must not be null");
        return new AuthorizedSsfStreamAdministrationService(service, issuer, authorizer);
    }

    /**
     * @return all streams of the transmitter, of every receiver
     */
    List<SsfEventStream> getEventStreams();

    /**
     * @param streamId the identifier of a stream
     * @return the stream, empty if the transmitter has none with that identifier
     */
    Optional<SsfEventStream> findEventStream(String streamId);

    /**
     * Changes the status of a stream and tells its receiver with a stream updated event
     * (SSF 1.0, section 8.1.5). A stream that has the status already is left as it is and
     * no event is sent.
     *
     * <p>
     * The status is the receiver's to change as well (section 8.1.2.2): a stream that is
     * paused or disabled here can be enabled by its receiver.
     * @param streamId the identifier of the stream
     * @param status {@code enabled}, {@code paused} or {@code disabled}
     * @param reason why, for the receiver to read; may be {@code null}
     * @return the status of the stream now
     * @throws SsfTransmitterException if there is no such stream or the status is none
     */
    SsfStreamStatus updateStatus(String streamId, String status, String reason);

    /**
     * Deletes a stream, with what waits for it and what its receiver registered. The
     * receiver is not told: there is no event for it, its next request for the stream is
     * answered with 404.
     * @param streamId the identifier of the stream
     * @throws SsfTransmitterException if there is no such stream
     */
    void deleteStream(String streamId);

    /**
     * Pauses, disables or deletes the streams whose receiver was not seen for the
     * inactivity timeout of the transmitter (SSF 1.0, section 8.1.1,
     * {@code inactivity_timeout}), as its settings say. A stream that is paused or
     * disabled for it is told so with a stream updated event, as the specification asks.
     * A transmitter runs this by itself, every so often; it does nothing without a
     * timeout.
     * @return the streams it acted on, as they were
     */
    List<SsfEventStream> expireInactiveStreams();

    /**
     * Sends a verification event to a stream that its receiver did not ask for, to see
     * that the stream delivers (SSF 1.0, section 8.1.4.1: a transmitter may send one at
     * any time). It has no {@code state}. A disabled stream gets one only if the
     * transmitter sends verification events whatever the status, see
     * {@code SsfReceiverRegistration#verificationRegardlessOfStatus()}.
     * @param streamId the identifier of the stream
     * @throws SsfTransmitterException if there is no such stream
     */
    void sendVerification(String streamId);

}
