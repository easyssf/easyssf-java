package org.easyssf.transmitter.auth.oauth2;

import java.util.Map;
import java.util.Optional;

/**
 * Verifies the DPoP proof of a request (RFC 9449, section 4.3): that it is a proof at
 * all, signed with the key it names, made for the method and the URL of the request, not
 * too old and not seen before. Whether that key is the one the access token is bound to,
 * and whether the proof is for this token, is checked by
 * {@link AccessTokenSsfReceiverAuthenticator} from what this returns.
 *
 * <p>
 * An authenticator that has none refuses every token that is bound to a key.
 */
@FunctionalInterface
public interface SsfDpopProofVerifier {

    /**
     * @param proof the value of the {@code DPoP} header
     * @param method the method of the request
     * @param targetUri the URL of the request without query and fragment (RFC 9449,
     * section 4.2)
     * @param accessToken the access token the request came with
     * @return the proof, empty if it is not a good one
     */
    Optional<Proof> verify(String proof, String method, String targetUri,
            AccessTokenSsfReceiverAuthenticator.AccessToken accessToken);

    /**
     * A proof that was verified.
     *
     * @param jwk the public key in its header, the one it is signed with
     * @param claims its claims
     */
    record Proof(
            Map<String, Object> jwk,
            Map<String, Object> claims
    ) {
    }

}
