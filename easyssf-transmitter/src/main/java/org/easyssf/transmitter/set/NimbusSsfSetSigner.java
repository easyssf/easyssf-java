package org.easyssf.transmitter.set;

import java.util.Map;
import java.util.UUID;

import org.easyssf.core.support.SsfAssert;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.factories.DefaultJWSSignerFactory;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Signs SETs with a key held in memory.
 */
public class NimbusSsfSetSigner implements SsfSetSigner {

    /**
     * The {@code typ} header of a SET (RFC 8417, section 2.3).
     */
    public static final String SECEVENT_JWT_TYPE = "secevent+jwt";

    private final JWK key;

    private final JWSAlgorithm algorithm;

    private final JWSSigner signer;

    /**
     * Signs with RS256, the algorithm the CAEP Interoperability Profile 1.0 requires
     * (section 2.6).
     * @param key the private key, with a key id
     */
    public NimbusSsfSetSigner(RSAKey key) {
        this(key, JWSAlgorithm.RS256);
    }

    /**
     * @param key the private key, with a key id
     * @param algorithm the algorithm to sign with, one the key supports
     */
    public NimbusSsfSetSigner(JWK key, JWSAlgorithm algorithm) {
        SsfAssert.notNull(key, "key must not be null");
        SsfAssert.notNull(algorithm, "algorithm must not be null");
        SsfAssert.isTrue(key.isPrivate(), "key must be a private key");
        SsfAssert.hasText(key.getKeyID(), "key must have a key id");
        this.key = key;
        this.algorithm = algorithm;
        try {
            this.signer = new DefaultJWSSignerFactory().createJWSSigner(key, algorithm);
        }
        catch (JOSEException ex) {
            throw new IllegalArgumentException("The key cannot sign with " + algorithm, ex);
        }
    }

    /**
     * A signer with a new RSA key of 2048 bits that is gone when the process ends, for
     * tests and examples.
     */
    public static NimbusSsfSetSigner generate() {
        try {
            return new NimbusSsfSetSigner(new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate());
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("Could not generate a signing key", ex);
        }
    }

    @Override
    public String sign(Map<String, Object> claims) {
        SsfAssert.notNull(claims, "claims must not be null");
        JWSHeader header = new JWSHeader.Builder(this.algorithm).type(new JOSEObjectType(SECEVENT_JWT_TYPE))
            .keyID(this.key.getKeyID())
            .build();
        JWSObject jws = new JWSObject(header, new Payload(JSONObjectUtils.toJSONString(claims)));
        try {
            jws.sign(this.signer);
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("Could not sign the SET", ex);
        }
        return jws.serialize();
    }

    @Override
    public Map<String, Object> jwkSet() {
        return new JWKSet(this.key.toPublicJWK()).toJSONObject();
    }

}
