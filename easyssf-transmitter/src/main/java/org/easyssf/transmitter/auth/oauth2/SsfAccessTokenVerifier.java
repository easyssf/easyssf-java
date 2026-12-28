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
     * Verifies a token and returns its claims. The claims may be as the JSON of the token
     * has them or as a framework has converted them; what is read of them takes both:
     * <ul>
     * <li>{@code iss}: a string, or anything whose {@code toString()} is the issuer, a
     * {@code URL} for instance;</li>
     * <li>{@code aud}: a string or a list of strings (RFC 7519, section 4.1.3);</li>
     * <li>{@code scope} or {@code scp}: a string of scopes separated by spaces (RFC 9068,
     * section 2.2.3), or a list of strings;</li>
     * <li>the claims the client is read from and the ones that show whose token it is,
     * {@code client_id}, {@code azp}, {@code sub} and what is configured: strings;</li>
     * <li>{@code cnf}: a map (RFC 7800, section 3.1).</li>
     * </ul>
     * {@code exp}, {@code nbf} and {@code iat} are not read again: checking them is the
     * verifier's, and they may be numbers, dates or instants.
     * @param token the access token as it was sent
     * @return the claims of the token, {@code null} if it is not a good token of the
     * issuer
     * @throws RuntimeException if the token cannot be verified for a reason that is not
     * the token's, the keys of the issuer could not be read for instance; the token is
     * refused then, and the reason logged
     */
    Map<String, Object> verify(String token);

}
