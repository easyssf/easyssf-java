package org.easyssf.transmitter.auth;

import org.easyssf.core.support.SsfAssert;

/**
 * Tells which receiver calls the stream management API or the poll endpoint, by the
 * {@code Authorization} header of the request (SSF 1.0, section 7.1.1 leaves the scheme
 * to the transmitter; RFC 6750 for bearer tokens).
 */
public interface SsfReceiverAuthenticator {

    /**
     * @param authorizationHeader the {@code Authorization} header of the request,
     * {@code null} if it has none
     */
    Result authenticate(String authorizationHeader);

    /**
     * @param receiver the receiver, {@code null} if the request is not authenticated
     * @param refused whether the request carried credentials that were not accepted, as
     * opposed to none
     */
    record Result(String receiver, boolean refused) {

        public static Result of(String receiver) {
            SsfAssert.hasText(receiver, "receiver must not be empty");
            return new Result(receiver, false);
        }

        /**
         * The request carried no credentials.
         */
        public static Result missing() {
            return new Result(null, false);
        }

        /**
         * The request carried credentials that were not accepted.
         */
        public static Result rejected() {
            return new Result(null, true);
        }

        public boolean isAuthenticated() {
            return this.receiver != null;
        }

    }

}
