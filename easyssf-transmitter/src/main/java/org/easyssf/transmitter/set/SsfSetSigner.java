package org.easyssf.transmitter.set;

import java.util.Map;

/**
 * Signs Security Event Tokens (RFC 8417) and publishes the keys a receiver verifies them
 * with. An implementation may hold its key in a key management service or a hardware
 * security module.
 */
public interface SsfSetSigner {

    /**
     * @param claims the claims of the SET
     * @return the SET in JWS compact serialization, with the {@code typ} header
     * {@code secevent+jwt} (RFC 8417, section 2.3)
     */
    String sign(Map<String, Object> claims);

    /**
     * @return the JWK Set (RFC 7517, section 5) with the public keys of this signer,
     * published at the {@code jwks_uri} of the transmitter metadata
     */
    Map<String, Object> jwkSet();

}
