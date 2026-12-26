package org.easyssf.transmitter.stream;

import java.time.Duration;

/**
 * A request of a receiver the transmitter refuses.
 */
public class SsfTransmitterException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Why a request is refused, with the HTTP status the stream management API answers
     * with (SSF 1.0, section 8.1).
     */
    public enum Reason {

        /**
         * The request cannot be parsed or is otherwise invalid.
         */
        INVALID_REQUEST(400),

        /**
         * There is no such stream, or it is not a stream of this receiver.
         */
        NOT_FOUND(404),

        /**
         * The receiver has a stream already (SSF 1.0, section 8.1.1.1).
         */
        CONFLICT(409),

        /**
         * The receiver asks more often than the transmitter answers (SSF 1.0, section
         * 8.1.4.2: verification requests, see {@code min_verification_interval}).
         */
        TOO_MANY_REQUESTS(429);

        private final int status;

        Reason(int status) {
            this.status = status;
        }

        public int status() {
            return this.status;
        }

    }

    private final Reason reason;

    private final Duration retryAfter;

    public SsfTransmitterException(Reason reason, String message) {
        this(reason, message, null);
    }

    /**
     * @param retryAfter for {@link Reason#TOO_MANY_REQUESTS}: after how long the request
     * is answered again, which the receiver is told ({@code Retry-After})
     */
    public SsfTransmitterException(Reason reason, String message, Duration retryAfter) {
        super(message);
        this.reason = reason;
        this.retryAfter = retryAfter;
    }

    /**
     * @return after how long the request is answered again, {@code null} if that is not
     * what was wrong with it
     */
    public Duration getRetryAfter() {
        return this.retryAfter;
    }

    public Reason getReason() {
        return this.reason;
    }

}
