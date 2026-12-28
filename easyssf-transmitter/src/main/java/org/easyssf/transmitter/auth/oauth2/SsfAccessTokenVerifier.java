package org.easyssf.transmitter.auth.oauth2;

import java.util.Map;

/**
 * Verifies the access tokens of one authorization server that are JWTs (RFC 9068), as a
 * resource server does: the signature with the keys of the issuer, that the token is of
 * that issuer, and that it has not expired. This is what a framework has already, a JWT
 * decoder or a token verifier of its own; {@link IssuerSsfReceiverAuthenticator} decides
 * from the claims whether the token is one of a receiver.
 */
@FunctionalInterface
public interface SsfAccessTokenVerifier {

    /**
     * @param token the access token as it was sent
     * @return the claims of the token, {@code null} if it is not a good token of the
     * issuer
     * @throws RuntimeException if the token cannot be verified for a reason that is not
     * the token's, the keys of the issuer could not be read for instance; the token is
     * refused then, and the reason logged
     */
    Map<String, Object> verify(String token);

}
