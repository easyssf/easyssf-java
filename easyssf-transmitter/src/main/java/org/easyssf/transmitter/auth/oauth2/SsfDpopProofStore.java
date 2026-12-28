package org.easyssf.transmitter.auth.oauth2;

import java.time.Instant;

/**
 * Remembers the DPoP proofs that were used, so that one is not used twice (RFC 9449,
 * section 11.1): a proof that is read off a request is good for that request only.
 *
 * <p>
 * {@link InMemorySsfDpopProofStore} remembers within one process. Where several instances
 * of an application answer the same receivers, a proof that one of them has seen is new
 * to the others for as long as it is not too old; a store they share closes that.
 */
@FunctionalInterface
public interface SsfDpopProofStore {

    /**
     * Notes that a proof is used, if it was not used before.
     * @param proofId names the proof: derived from its {@code jti} and what it was made
     * for, not the {@code jti} itself
     * @param until when the proof is too old to be accepted anyway and may be forgotten
     * @return whether the proof is used for the first time; {@code false} also if the
     * store cannot remember it, as a proof that may be used again is refused
     */
    boolean firstUse(String proofId, Instant until);

}
