package org.easyssf.transmitter.delivery.push;

import java.net.URI;
import java.time.Duration;

/**
 * Sends one SET to the push endpoint of a receiver (RFC 8935, section 2).
 */
public interface SsfSetPusher {

    /**
     * @param endpoint the push endpoint of the receiver
     * @param authorizationHeader the {@code Authorization} header the receiver asked for
     * (SSF 1.0, section 6.1.1), {@code null} to send none
     * @param encodedSet the SET in JWS compact serialization
     * @return what became of it; does not throw for a receiver that cannot be reached
     */
    Result push(URI endpoint, String authorizationHeader, String encodedSet);

    /**
     * Sends a SET of a stream: what the handler of pushes calls. A pusher that authorizes
     * its pushes by the stream they are for overrides this, as {@link SsfHttpSetPusher}
     * does with its {@link SsfPushAuthorizer}; by default the stream is left aside and
     * its header sent, see {@link #push(URI, String, String)}.
     * @param endpoint the push endpoint of the receiver
     * @param encodedSet the SET in JWS compact serialization
     * @param context the stream, with the {@code Authorization} header its receiver asked
     * for
     * @return what became of it; does not throw for a receiver that cannot be reached
     */
    default Result push(URI endpoint, String encodedSet, SsfPushAuthorizer.Context context) {
        return push(endpoint, context.authorizationHeader(), encodedSet);
    }

    /**
     * What became of a push.
     */
    enum Outcome {

        /**
         * The receiver took the SET (RFC 8935, section 2.2).
         */
        ACCEPTED,

        /**
         * The receiver answered with an error (RFC 8935, section 2.3): it would refuse
         * the same SET again.
         */
        REFUSED,

        /**
         * The receiver could not be reached or failed: the SET is worth another try.
         */
        FAILED

    }

    /**
     * @param outcome what became of the push
     * @param status the HTTP status of the receiver, 0 if there was no response
     * @param error the {@code err} of the receiver (RFC 8935, section 2.4) or what went
     * wrong, {@code null} if the SET was accepted
     * @param description the {@code description} of the receiver, may be {@code null}
     * @param retryAfter for a push that failed: how long the receiver asks to wait before
     * the next one ({@code Retry-After}, RFC 9110, section 10.2.3), {@code null} if it
     * did not say
     */
    record Result(
            Outcome outcome,
            int status,
            String error,
            String description,
            Duration retryAfter
    ) {

        public Result(Outcome outcome, int status, String error, String description) {
            this(outcome, status, error, description, null);
        }

        public static Result accepted(int status) {
            return new Result(Outcome.ACCEPTED, status, null, null, null);
        }

    }

}
