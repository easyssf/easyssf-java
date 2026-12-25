package org.easyssf.receiver.stream;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.stream.SsfStreamEvent;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.receiver.event.SsfEventContext;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Validates stream verification events (SSF 1.0, section 8.1.4.1) and keeps track of the
 * verifications this receiver requested.
 *
 * <p>
 * A verification event has to be about the stream of the receiver: its {@code sub_id} is
 * an {@code opaque} identifier with the identifier of the stream. If it echoes a
 * {@code state}, that has to be a state the receiver sent with a verification request
 * that was not answered yet, or was answered a moment ago: the SET that answered it is
 * delivered again when a handler failed on it. An event without {@code state} was
 * initiated by the transmitter and is accepted.
 *
 * <p>
 * A verification request is waited for {@link #setPendingStateLifetime 5 minutes}. The
 * states are kept in memory, so with several instances the answer may arrive at another
 * one than the instance that asked; that instance must not reject the verification events
 * that follow for good.
 */
public class SsfStreamVerification {

    private static final Logger logger = LoggerFactory.getLogger(SsfStreamVerification.class);

    /** more verification requests than that are not waited for at a time */
    static final int MAX_PENDING_STATES = 100;

    /** the states of the verification requests not answered yet, with when they expire */
    private final Map<String, Instant> pendingStates = new ConcurrentHashMap<>();

    /**
     * The states of the verification requests that were answered, with when they expire:
     * the SET that answered a request is delivered again when a handler failed on it, or
     * as a duplicate, and is not to be rejected for a state that was used up
     */
    private final Map<String, Instant> answeredStates = new ConcurrentHashMap<>();

    private Duration pendingStateLifetime = Duration.ofMinutes(5);

    private InstantSource clock = InstantSource.system();

    private Supplier<String> streamId = () -> null;

    private boolean rejectUnrequestedState;

    /**
     * Sets a supplier of the identifier of the stream of this receiver, {@code null} as
     * long as it is not known. The subject of verification events is not checked while it
     * is unknown.
     */
    public void setStreamId(Supplier<String> streamId) {
        SsfAssert.notNull(streamId, "streamId must not be null");
        this.streamId = streamId;
    }

    /**
     * Whether a verification event with a {@code state} is rejected when the receiver is
     * not waiting for the answer to a verification request. By default such an event is
     * accepted, since some transmitters add a state to the verification events they
     * initiate themselves.
     */
    public void setRejectUnrequestedState(boolean rejectUnrequestedState) {
        this.rejectUnrequestedState = rejectUnrequestedState;
    }

    /**
     * Sets how long the answer to a verification request is waited for, 5 minutes by
     * default. Afterwards its state is forgotten: a verification event that echoes it is
     * treated like one with a state the receiver did not ask for, and the request no
     * longer makes the receiver reject events with another state.
     */
    public void setPendingStateLifetime(Duration pendingStateLifetime) {
        SsfAssert.isTrue(pendingStateLifetime != null && pendingStateLifetime.isPositive(),
                "pendingStateLifetime must be positive");
        this.pendingStateLifetime = pendingStateLifetime;
    }

    void setClock(InstantSource clock) {
        this.clock = clock;
    }

    /**
     * Creates a state for a verification request and remembers it until the verification
     * event that echoes it arrived, or until the {@link #setPendingStateLifetime
     * lifetime} of the request is over.
     */
    public String newState() {
        forgetExpiredStates();
        // the request that was sent first is the least likely to be answered still
        makeRoom(this.pendingStates);
        String state = UUID.randomUUID().toString();
        this.pendingStates.put(state, this.clock.instant().plus(this.pendingStateLifetime));
        return state;
    }

    private static void makeRoom(Map<String, Instant> states) {
        while (states.size() >= MAX_PENDING_STATES) {
            states.entrySet()
                .stream()
                .min(Map.Entry.comparingByValue())
                .ifPresent((oldest) -> states.remove(oldest.getKey()));
        }
    }

    private void forgetExpiredStates() {
        Instant now = this.clock.instant();
        this.pendingStates.values().removeIf((expiry) -> !expiry.isAfter(now));
        this.answeredStates.values().removeIf((expiry) -> !expiry.isAfter(now));
    }

    /**
     * Asks the transmitter to send a verification event on the stream.
     * @return the state the verification event has to echo
     */
    public String requestVerification(SsfStreamClient streamClient, String streamId) {
        String state = newState();
        try {
            streamClient.requestVerification(streamId, state);
        }
        catch (RuntimeException ex) {
            this.pendingStates.remove(state);
            throw ex;
        }
        return state;
    }

    /**
     * Whether a verification request was sent that has not been answered yet.
     */
    public boolean isPending() {
        forgetExpiredStates();
        return !this.pendingStates.isEmpty();
    }

    /**
     * Validates the verification event of a SET, if it has one.
     * @throws SsfSetVerificationException if the event is about another stream or echoes
     * a state that is not expected
     */
    public void validate(SsfEventContext eventContext) {
        if (!eventContext.hasEvent(SsfEventTypes.SSF_STREAM_VERIFICATION)) {
            return;
        }
        String expectedStreamId = this.streamId.get();
        Map<String, Object> subjectId = eventContext.eventToken().subjectId();
        // SSF 1.0 8.1.4.1: the sub_id of a verification event is opaque and names the
        // stream
        if (expectedStreamId != null && (subjectId == null || !"opaque".equals(subjectId.get("format"))
                || !expectedStreamId.equals(subjectId.get("id")))) {
            throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_REQUEST,
                    "The verification event is not about the stream of this receiver");
        }
        // the state as it was sent, not SsfStreamEvent.state(): a state that is no text
        // is
        // still a state, and one the receiver did not ask for
        Object state = eventContext.events(SsfStreamEvent.class)
            .stream()
            .filter(SsfStreamEvent::isVerification)
            .map((event) -> event.payload().get("state"))
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
        forgetExpiredStates();
        if (state == null) {
            return;
        }
        if (this.pendingStates.remove(state) != null) {
            makeRoom(this.answeredStates);
            this.answeredStates.put(state.toString(), this.clock.instant().plus(this.pendingStateLifetime));
            return;
        }
        if (this.answeredStates.containsKey(state)) {
            // the SET that answered the request, delivered again
            return;
        }
        if (!this.pendingStates.isEmpty() || this.rejectUnrequestedState) {
            throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_STATE,
                    "The state of the verification event is not the one this receiver sent");
        }
        logger.debug("Accepting a verification event with a state although no verification was requested");
    }

}
