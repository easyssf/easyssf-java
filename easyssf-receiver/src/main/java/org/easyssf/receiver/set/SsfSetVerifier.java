package org.easyssf.receiver.set;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;

/**
 * Verifies an encoded Security Event Token (RFC 8417).
 */
public interface SsfSetVerifier {

    /**
     * Verifies the signature and claims of the given SET.
     * @param encodedSet the SET in JWS compact serialization
     * @return the verified token
     * @throws SsfSetVerificationException if the SET is invalid
     * @throws SsfTransmitterUnavailableException if the transmitter's metadata or keys
     * cannot be obtained
     */
    SsfEventToken verify(String encodedSet);

    /**
     * Whether SETs of the given issuer are verified by this verifier, that is whether the
     * issuer is one of the transmitters of the receiver. The issuer of a SET that was
     * rejected is not verified: before it is used for something that is kept, a metric
     * tag for instance, it has to be a known one, or every caller of the push endpoint
     * could add a value of its own.
     * @param issuer the issuer, may be {@code null}
     * @return {@code false} by default, as for a verifier that does not tell
     */
    default boolean knowsIssuer(String issuer) {
        return false;
    }

}
