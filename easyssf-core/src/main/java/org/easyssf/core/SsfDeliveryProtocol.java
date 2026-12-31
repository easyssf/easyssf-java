package org.easyssf.core;

import java.util.Set;

/**
 * The names the two delivery methods are spoken with: the media type of a SET, the
 * members of a poll request and response (RFC 8936), the members of an error and the
 * error codes (RFC 8935, shared by RFC 8936). A receiver and a transmitter write them
 * from here, so that both sides spell them the same.
 */
public final class SsfDeliveryProtocol {

    /**
     * The media type of a SET that is pushed (RFC 8935, section 2.1).
     */
    public static final String SET_MEDIA_TYPE = "application/secevent+jwt";

    /**
     * The {@code typ} header of a SET (RFC 8417, section 2.3).
     */
    public static final String SET_JWT_TYPE = "secevent+jwt";

    // ---- a poll request (RFC 8936, section 2.2)

    /**
     * How many SETs the receiver takes at most; 0 to only acknowledge.
     */
    public static final String MAX_EVENTS = "maxEvents";

    /**
     * Whether the transmitter answers at once, also without SETs, rather than waiting for
     * some (long polling).
     */
    public static final String RETURN_IMMEDIATELY = "returnImmediately";

    /**
     * The {@code jti}s of the SETs the receiver acknowledges.
     */
    public static final String ACK = "ack";

    /**
     * The SETs the receiver could not accept, an error each by {@code jti} (RFC 8936,
     * section 2.6).
     */
    public static final String SET_ERRS = "setErrs";

    // ---- a poll response (RFC 8936, section 2.3)

    /**
     * The SETs, each by its {@code jti}.
     */
    public static final String SETS = "sets";

    /**
     * Whether the transmitter has more SETs than the response holds.
     */
    public static final String MORE_AVAILABLE = "moreAvailable";

    // ---- an error: the response to a push that is refused (RFC 8935, section 2.3), and
    // an entry of setErrs

    /**
     * The error code, one of section 2.4 of RFC 8935.
     */
    public static final String ERR = "err";

    /**
     * What went wrong, for a person to read.
     */
    public static final String DESCRIPTION = "description";

    // ---- the error codes (RFC 8935, section 2.4)

    /**
     * The request or the SET cannot be parsed or is otherwise invalid.
     */
    public static final String ERROR_INVALID_REQUEST = "invalid_request";

    /**
     * The key of the SET is not known, or the SET cannot be verified or decrypted with
     * it.
     */
    public static final String ERROR_INVALID_KEY = "invalid_key";

    /**
     * The issuer of the SET is not one the receiver takes SETs from.
     */
    public static final String ERROR_INVALID_ISSUER = "invalid_issuer";

    /**
     * The SET is for another audience.
     */
    public static final String ERROR_INVALID_AUDIENCE = "invalid_audience";

    /**
     * The receiver could not authenticate the transmitter.
     */
    public static final String ERROR_AUTHENTICATION_FAILED = "authentication_failed";

    /**
     * The transmitter is not allowed to deliver to the receiver.
     */
    public static final String ERROR_ACCESS_DENIED = "access_denied";

    /**
     * A verification event carries another {@code state} than the receiver asked with. No
     * code of a specification: SSF 1.0 says what a receiver compares (section 8.1.4.2)
     * and not what it answers, and the receiver of easyssf answers with this one.
     */
    public static final String ERROR_INVALID_STATE = "invalid_state";

    // ---- the members by the message they belong to

    /**
     * The members of a poll request (RFC 8936, section 2.2).
     */
    public static final Set<String> POLL_REQUEST_MEMBERS = Set.of(MAX_EVENTS, RETURN_IMMEDIATELY, ACK, SET_ERRS);

    /**
     * The members of a poll response (RFC 8936, section 2.3).
     */
    public static final Set<String> POLL_RESPONSE_MEMBERS = Set.of(SETS, MORE_AVAILABLE);

    /**
     * The members of an error: of the response to a push or a poll that is refused (RFC
     * 8935, section 2.3; RFC 8936, section 2.5.1), and of an entry of {@link #SET_ERRS}
     * (RFC 8936, section 2.6).
     */
    public static final Set<String> ERROR_MEMBERS = Set.of(ERR, DESCRIPTION);

    private SsfDeliveryProtocol() {
    }

    /**
     * The error codes easyssf knows: the ones of RFC 8935, section 2.4, the ones an OAuth
     * 2.0 protected resource or token endpoint answers with (RFC 6749, section 5.2; RFC
     * 6750, section 3.1), and the ones easyssf has besides where no specification names
     * one, as a receiver and a transmitter of easyssf may well talk to each other.
     */
    private static final Set<String> KNOWN_ERROR_CODES = Set.of(
            // RFC 8935, section 2.4: what a receiver answers a SET with, and reports in
            // setErrs (RFC 8936, section 2.4)
            ERROR_INVALID_REQUEST, ERROR_INVALID_KEY, ERROR_INVALID_ISSUER, ERROR_INVALID_AUDIENCE,
            ERROR_AUTHENTICATION_FAILED, ERROR_ACCESS_DENIED,
            // OAuth 2.0: a protected resource (RFC 6750, section 3.1)
            "invalid_token", "insufficient_scope",
            // OAuth 2.0: a token endpoint (RFC 6749, section 5.2)
            "invalid_client", "invalid_grant", "unauthorized_client", "unsupported_grant_type", "invalid_scope",
            // OAuth 2.0: an authorization server that cannot answer (RFC 6749, section
            // 4.1.2.1)
            "server_error", "temporarily_unavailable",
            // easyssf: what its receiver refuses a verification event with whose state
            // is not the one it asked with (SSF 1.0, section 8.1.4.2 has no code for it)
            ERROR_INVALID_STATE,
            // easyssf: what its transmitter answers a stream management request with,
            // for which SSF 1.0 names no codes
            "not_found", "conflict", "too_many_requests");

    /**
     * The error code of an error response of the other side, for a message that is stored
     * or shown: the code if it is one easyssf knows, and nothing otherwise. What the
     * other side puts where a code belongs is text of the other side, and may be anything
     * it was sent, a credential it echoes for instance. A code that is known is a word of
     * a specification.
     * @param code the value of {@code err} or {@code error}, may be anything
     * @return the code, {@code null} if it is none that is known
     */
    public static String knownErrorCode(Object code) {
        return (code instanceof String known && KNOWN_ERROR_CODES.contains(known)) ? known : null;
    }

}
