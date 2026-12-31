package org.easyssf.receiver.set;

import org.easyssf.core.SsfDeliveryProtocol;

/**
 * Thrown when a SET is rejected. Carries the error code reported to the transmitter (RFC
 * 8935, section 2.4).
 */
public class SsfSetVerificationException extends RuntimeException {

    public static final String INVALID_REQUEST = SsfDeliveryProtocol.ERROR_INVALID_REQUEST;

    public static final String INVALID_KEY = SsfDeliveryProtocol.ERROR_INVALID_KEY;

    public static final String INVALID_ISSUER = SsfDeliveryProtocol.ERROR_INVALID_ISSUER;

    public static final String INVALID_AUDIENCE = SsfDeliveryProtocol.ERROR_INVALID_AUDIENCE;

    /**
     * Whoever delivered the SET could not be authenticated (RFC 8935, section 2.4): for a
     * {@link SsfSetPolicy} that asks more of the sender than the push endpoint does.
     */
    public static final String AUTHENTICATION_FAILED = SsfDeliveryProtocol.ERROR_AUTHENTICATION_FAILED;

    /**
     * The transmitter may not deliver this SET to the receiver (RFC 8935, section 2.4):
     * for a {@link SsfSetPolicy} that does not take an event type or a subject from a
     * transmitter.
     */
    public static final String ACCESS_DENIED = SsfDeliveryProtocol.ERROR_ACCESS_DENIED;

    /**
     * The state of a verification event is not the expected one (SSF 1.0, section
     * 8.1.4.1).
     */
    public static final String INVALID_STATE = SsfDeliveryProtocol.ERROR_INVALID_STATE;

    private final String errorCode;

    public SsfSetVerificationException(String errorCode, String message) {
        this(errorCode, message, null);
    }

    public SsfSetVerificationException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return this.errorCode;
    }

}
