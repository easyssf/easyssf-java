package org.easyssf.core;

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

    private SsfDeliveryProtocol() {
    }

}
