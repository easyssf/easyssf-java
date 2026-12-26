package org.easyssf.transmitter.auth;

import java.util.Collection;
import java.util.List;

import org.easyssf.core.support.SsfAssert;

/**
 * Tells which receiver calls the stream management API or the poll endpoint of a
 * transmitter, and what it may do there, by the credentials of the request (SSF 1.0,
 * section 7.1.1 leaves the scheme to the transmitter; RFC 6750 for bearer tokens).
 */
@FunctionalInterface
public interface SsfReceiverAuthenticator {

    /**
     * @param request the request: the transmitter that is called, the
     * {@code Authorization} header, and what credentials bound to their holder are
     * checked against
     */
    Result authenticate(SsfAuthenticationRequest request);

    /**
     * For a caller that has nothing but the {@code Authorization} header, see
     * {@link SsfAuthenticationRequest#of(String, String)}.
     * @param issuer the issuer of the transmitter that is called
     * @param authorizationHeader the {@code Authorization} header of the request,
     * {@code null} if it has none
     */
    default Result authenticate(String issuer, String authorizationHeader) {
        return authenticate(SsfAuthenticationRequest.of(issuer, authorizationHeader));
    }

    /**
     * An authenticator that asks the given ones in their order and takes the first that
     * knows the receiver: one for each receiver with a token of its own, for example.
     * Without any, no request is authenticated.
     */
    static SsfReceiverAuthenticator anyOf(Collection<? extends SsfReceiverAuthenticator> authenticators) {
        SsfAssert.notNull(authenticators, "authenticators must not be null");
        List<SsfReceiverAuthenticator> candidates = List.copyOf(authenticators);
        return (request) -> {
            Result refusal = Result.missing();
            for (SsfReceiverAuthenticator candidate : candidates) {
                Result result = candidate.authenticate(request);
                if (result.isAuthenticated()) {
                    return result;
                }
                if (result.refused()) {
                    refusal = result;
                }
            }
            // credentials that were sent and that nobody accepted are refused, RFC 6750,
            // section 3.1
            if (!refusal.refused() && hasCredentials(request)) {
                return Result.rejected();
            }
            return refusal;
        };
    }

    /**
     * An authenticator for the receivers of one transmitter: the given one is asked when
     * that transmitter is called, and at every other transmitter its receivers are
     * unknown. Without it an authenticator that does not look at the issuer makes the
     * credentials of one tenant credentials for all.
     * @param issuer the issuer of the transmitter, as its settings have it
     */
    static SsfReceiverAuthenticator forIssuer(String issuer, SsfReceiverAuthenticator authenticator) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(authenticator, "authenticator must not be null");
        return (request) -> {
            if (issuer.equals(request.issuer())) {
                return authenticator.authenticate(request);
            }
            return hasCredentials(request) ? Result.rejected() : Result.missing();
        };
    }

    private static boolean hasCredentials(SsfAuthenticationRequest request) {
        return request.authorization() != null && !request.authorization().isBlank();
    }

    /**
     * @param receiver the receiver, {@code null} if the request is not authenticated; a
     * name is unique for one transmitter only
     * @param refused whether the request carried credentials that were not accepted, as
     * opposed to none
     * @param access what the receiver may do, {@code null} if the request is not
     * authenticated
     */
    record Result(
            String receiver,
            boolean refused,
            SsfReceiverAccess access
    ) {

        /**
         * A receiver that may do everything.
         */
        public static Result of(String receiver) {
            return of(receiver, SsfReceiverAccess.MANAGE);
        }

        /**
         * A receiver and what it may do. With {@link SsfReceiverAccess#NONE} the receiver
         * is known, but its credentials are not for the transmitter: a token without a
         * scope of SSF, which is answered with {@code 403}.
         */
        public static Result of(String receiver, SsfReceiverAccess access) {
            SsfAssert.hasText(receiver, "receiver must not be empty");
            SsfAssert.notNull(access, "access must not be null");
            return new Result(receiver, false, access);
        }

        /**
         * The request carried no credentials.
         */
        public static Result missing() {
            return new Result(null, false, null);
        }

        /**
         * The request carried credentials that are not accepted.
         */
        public static Result rejected() {
            return new Result(null, true, null);
        }

        public boolean isAuthenticated() {
            return this.receiver != null;
        }

        /**
         * @return whether the receiver may do what needs the given access
         */
        public boolean allows(SsfReceiverAccess required) {
            return this.access != null && this.access.allows(required);
        }

    }

}
