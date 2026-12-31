package org.easyssf.transmitter.set;

import java.text.ParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.core.support.SsfAssert;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyOperation;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Signs SETs with a key held in memory, and publishes that key and others.
 *
 * <p>
 * <b>Changing the key.</b> A SET is signed when it is queued and may wait for days before
 * it is delivered, and a receiver looks the key of a SET up by its {@code kid} in the JWK
 * Set. So a key that no longer signs has to stay published until the SETs signed with it
 * are gone: delivered or given up, which is the time entries may wait in the outbox, plus
 * the time a receiver takes to verify what it was handed. {@link #rotate(JWK)} starts
 * signing with a new key and keeps the one before published; {@link #retire(String)}
 * takes a key out of the JWK Set when that time is over. A key can also be published
 * before it signs, so that receivers that keep the JWK Set for a while have it in time:
 * give it as one of the other keys, and rotate to it later.
 *
 * <p>
 * The keys are those of this object: several instances of an application change keys by
 * being given the same new set of keys, not by one of them calling {@code rotate}.
 */
public class NimbusSsfSetSigner implements SsfSetSigner {

    /**
     * The {@code typ} header of a SET (RFC 8417, section 2.3).
     */
    public static final String SECEVENT_JWT_TYPE = SsfDeliveryProtocol.SET_JWT_TYPE;

    /** the key that signs and the keys that are published, replaced as a whole */
    private volatile Keys keys;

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
        this(key, algorithm, List.of());
    }

    /**
     * @param key the private key that signs, with a key id
     * @param algorithm the algorithm to sign with, one the key supports
     * @param otherKeys keys that are published and do not sign, each with a key id: keys
     * that signed before, whose SETs may still be on their way, and a key that is going
     * to sign. Only their public parts are kept
     */
    public NimbusSsfSetSigner(JWK key, JWSAlgorithm algorithm, Collection<? extends JWK> otherKeys) {
        SsfAssert.notNull(otherKeys, "otherKeys must not be null");
        this.keys = keys(key, algorithm, otherKeys);
    }

    /**
     * A signer with a new RSA key of 2048 bits that is gone when the process ends, for
     * tests and examples.
     */
    public static NimbusSsfSetSigner generate() {
        return new NimbusSsfSetSigner(generateKey());
    }

    /**
     * A signer for a set of keys: the first private key signs, with
     * {@linkplain #algorithmOf(JWK) its algorithm}, and all keys are published. That is
     * the form in which several instances of an application are given the same keys, and
     * in which a key is changed for all of them: a new set with the new key first and the
     * key before still in it.
     * @param jwkSet the keys, each with a key id; one of them at least a private key
     */
    public static NimbusSsfSetSigner of(JWKSet jwkSet) {
        SsfAssert.notNull(jwkSet, "jwkSet must not be null");
        JWK signing = jwkSet.getKeys()
            .stream()
            .filter(JWK::isPrivate)
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("The JWK Set has no private key to sign with"));
        List<JWK> others = jwkSet.getKeys().stream().filter((key) -> key != signing).toList();
        return new NimbusSsfSetSigner(signing, algorithmOf(signing), others);
    }

    /**
     * A signer for a private key as a file or a secret holds it, with
     * {@linkplain #algorithmOf(JWK) its algorithm}.
     * @param jwk the private key as a JWK (RFC 7517), in JSON
     * @throws IllegalArgumentException if it is no JWK, or none to sign with
     */
    public static NimbusSsfSetSigner ofJwk(String jwk) {
        SsfAssert.hasText(jwk, "jwk must not be empty");
        try {
            JWK key = JWK.parse(jwk);
            return new NimbusSsfSetSigner(key, algorithmOf(key));
        }
        catch (ParseException ex) {
            throw new IllegalArgumentException("Not a JWK: " + whyNot(jwk, ex));
        }
    }

    /**
     * A signer for a set of keys as a file or a secret holds it, see {@link #of(JWKSet)}.
     * @param jwkSet the keys as a JWK Set (RFC 7517, section 5), in JSON
     * @throws IllegalArgumentException if it is no JWK Set, or has no key to sign with
     */
    public static NimbusSsfSetSigner ofJwkSet(String jwkSet) {
        SsfAssert.hasText(jwkSet, "jwkSet must not be empty");
        try {
            return of(JWKSet.parse(jwkSet));
        }
        catch (ParseException ex) {
            throw new IllegalArgumentException("Not a JWK Set: " + whyNot(jwkSet, ex));
        }
    }

    /**
     * @return a new RSA key of 2048 bits with a random key id
     */
    public static RSAKey generateKey() {
        try {
            return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("Could not generate a signing key", ex);
        }
    }

    /**
     * The algorithm a key signs with when nothing else is said: the {@code alg} of the
     * key if it has one, else the algorithm of its curve for an EC key and RS256, which
     * the CAEP Interoperability Profile 1.0 requires (section 2.6), for an RSA key.
     */
    public static JWSAlgorithm algorithmOf(JWK key) {
        SsfAssert.notNull(key, "key must not be null");
        if (key.getAlgorithm() != null) {
            return JWSAlgorithm.parse(key.getAlgorithm().getName());
        }
        if (key instanceof ECKey ecKey) {
            Curve curve = ecKey.getCurve();
            if (Curve.P_384.equals(curve)) {
                return JWSAlgorithm.ES384;
            }
            return Curve.P_521.equals(curve) ? JWSAlgorithm.ES512 : JWSAlgorithm.ES256;
        }
        return JWSAlgorithm.RS256;
    }

    /**
     * Starts signing with another key, with {@linkplain #algorithmOf(JWK) its algorithm}.
     * The key that signed until now stays published, see {@link #retire(String)}.
     * @param key the private key, with a key id that no published key has, unless it is
     * that key, published ahead
     */
    public void rotate(JWK key) {
        rotate(key, algorithmOf(key));
    }

    /**
     * Starts signing with another key. The key that signed until now stays published, see
     * {@link #retire(String)}.
     * @param key the private key, with a key id that no published key has, unless it is
     * that key, published ahead
     * @param algorithm the algorithm to sign with, one the key supports
     */
    public void rotate(JWK key, JWSAlgorithm algorithm) {
        Keys current = this.keys;
        List<JWK> others = new ArrayList<>();
        others.add(current.signing());
        // without the key itself, should it have been published ahead
        current.others().stream().filter((other) -> !other.getKeyID().equals(key.getKeyID())).forEach(others::add);
        this.keys = keys(key, algorithm, others);
    }

    /**
     * Takes a key that does not sign out of the JWK Set: every SET signed with it was
     * delivered or given up, and verified. A SET that is still on its way cannot be
     * verified after that.
     * @param keyId the key id
     * @return whether the key was published; {@code false} also for the key that signs,
     * which is not taken out
     */
    public boolean retire(String keyId) {
        Keys current = this.keys;
        List<JWK> others = current.others().stream().filter((other) -> !other.getKeyID().equals(keyId)).toList();
        if (others.size() == current.others().size()) {
            return false;
        }
        this.keys = new Keys(current.signing(), current.algorithm(), current.signer(), others);
        return true;
    }

    /**
     * @return the key id of the key that signs
     */
    public String keyId() {
        return this.keys.signing().getKeyID();
    }

    /**
     * @return the key ids of the keys in the JWK Set, the one that signs first
     */
    public List<String> publishedKeyIds() {
        Keys current = this.keys;
        List<String> keyIds = new ArrayList<>();
        keyIds.add(current.signing().getKeyID());
        current.others().forEach((other) -> keyIds.add(other.getKeyID()));
        return List.copyOf(keyIds);
    }

    @Override
    public String sign(Map<String, Object> claims) {
        SsfAssert.notNull(claims, "claims must not be null");
        // the key and its signer together, also while the key is being changed
        Keys current = this.keys;
        JWSHeader header = new JWSHeader.Builder(current.algorithm()).type(new JOSEObjectType(SECEVENT_JWT_TYPE))
            .keyID(current.signing().getKeyID())
            .build();
        JWSObject jws = new JWSObject(header, new Payload(JSONObjectUtils.toJSONString(claims)));
        try {
            jws.sign(current.signer());
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("Could not sign the SET", ex);
        }
        return jws.serialize();
    }

    @Override
    public Map<String, Object> jwkSet() {
        Keys current = this.keys;
        List<JWK> published = new ArrayList<>();
        published.add(published(current.signing()));
        published.addAll(current.others());
        return new JWKSet(published).toJSONObject();
    }

    /**
     * The public part of a key as it is published. A key may say what it is for with
     * {@code key_ops} (RFC 7517, section 4.3), and what a private key is for, its public
     * part is not: a key that signs is published as one that verifies, and likewise one
     * that decrypts or unwraps as one that encrypts or wraps. A key whose operations its
     * public part has none of is published with an empty list, and not without one, which
     * would say that it is for anything. Nimbus keeps the operations of the private key,
     * and a receiver that goes by them, Web Crypto for instance, refuses to verify with a
     * key that says {@code sign}.
     * @return the public key, {@code null} if the key has no public part
     */
    private static JWK published(JWK key) {
        JWK publicKey = key.toPublicJWK();
        if (publicKey == null || !key.isPrivate() || key.getKeyOperations() == null) {
            return publicKey;
        }
        List<String> operations = new ArrayList<>();
        for (KeyOperation operation : key.getKeyOperations()) {
            KeyOperation published = switch (operation) {
                case SIGN, VERIFY -> KeyOperation.VERIFY;
                case DECRYPT, ENCRYPT -> KeyOperation.ENCRYPT;
                case UNWRAP_KEY, WRAP_KEY -> KeyOperation.WRAP_KEY;
                // what is derived with both parts of a key is nothing its public part
                // does
                default -> null;
            };
            if (published != null && !operations.contains(published.identifier())) {
                operations.add(published.identifier());
            }
        }
        Map<String, Object> json = publicKey.toJSONObject();
        // also a list that is empty: a key without key_ops is one for anything, and a
        // receiver would verify with a key that is there to derive keys with
        json.put("key_ops", operations);
        try {
            return JWK.parse(json);
        }
        catch (ParseException ex) {
            throw new IllegalStateException("Could not publish the key " + key.getKeyID(), ex);
        }
    }

    /**
     * The signer for a key, by the type of the key. Not from the
     * {@code DefaultJWSSignerFactory} of Nimbus, which knows the signers of all key
     * types: the one for an Edwards curve needs Google Tink, an optional dependency of
     * Nimbus this module does not bring, and a native image, which is linked when it is
     * built, does not build without it.
     */
    private static JWSSigner signer(JWK key, JWSAlgorithm algorithm) {
        JWSSigner signer;
        try {
            if (key instanceof RSAKey rsaKey) {
                signer = new RSASSASigner(rsaKey);
            }
            else if (key instanceof ECKey ecKey) {
                signer = new ECDSASigner(ecKey);
            }
            else {
                throw new IllegalArgumentException(
                        "A SET is signed with an RSA or an EC key, not with one of the type " + key.getKeyType());
            }
        }
        catch (JOSEException ex) {
            throw new IllegalArgumentException("The key cannot sign with " + algorithm, ex);
        }
        if (!signer.supportedJWSAlgorithms().contains(algorithm)) {
            throw new IllegalArgumentException("The key cannot sign with " + algorithm);
        }
        return signer;
    }

    private static Keys keys(JWK key, JWSAlgorithm algorithm, Collection<? extends JWK> otherKeys) {
        SsfAssert.notNull(key, "key must not be null");
        SsfAssert.notNull(algorithm, "algorithm must not be null");
        SsfAssert.isTrue(key.isPrivate(), "key must be a private key");
        SsfAssert.hasText(key.getKeyID(), "key must have a key id");
        // RFC 7517, section 4.2: a key that says it is for encryption does not sign
        SsfAssert.isTrue(key.getKeyUse() == null || KeyUse.SIGNATURE.equals(key.getKeyUse()),
                "A SET is signed with a key whose use is sig or not said, not " + key.getKeyUse());
        // RFC 7517, section 4.3: what key_ops lists is all the key is for, also
        // where it has no use
        SsfAssert.isTrue(key.getKeyOperations() == null || key.getKeyOperations().contains(KeyOperation.SIGN),
                "A SET is signed with a key whose key_ops have sign or are not said, not " + key.getKeyOperations());
        JWSSigner signer = signer(key, algorithm);
        // by key id: a receiver finds the key of a SET by it, so it has to name one key
        Map<String, JWK> others = new LinkedHashMap<>();
        for (JWK other : otherKeys) {
            SsfAssert.notNull(other, "a published key must not be null");
            SsfAssert.hasText(other.getKeyID(), "a published key must have a key id");
            JWK published = published(other);
            SsfAssert.notNull(published, "a published key must have a public part");
            SsfAssert.isTrue(
                    !other.getKeyID().equals(key.getKeyID()) && others.put(other.getKeyID(), published) == null,
                    "Two keys have the key id " + other.getKeyID());
        }
        return new Keys(key, algorithm, signer, List.copyOf(others.values()));
    }

    /**
     * @param signing the private key that signs
     * @param algorithm the algorithm it signs with
     * @param signer signs with it
     * @param others the public keys that are published besides
     */
    private record Keys(
            JWK signing,
            JWSAlgorithm algorithm,
            JWSSigner signer,
            List<JWK> others
    ) {
    }

    /**
     * The members of a JWK that are private: of an RSA key (RFC 7518, section 6.3.2), of
     * an EC or an OKP key (section 6.2.2; RFC 8037, section 2) and of a symmetric one
     * (section 6.4.1).
     */
    private static final List<String> PRIVATE_MEMBERS = List.of("d", "p", "q", "dp", "dq", "qi", "k", "r", "t");

    /**
     * Why a text is no key, without anything of a private key: what the parser says is
     * for whoever configures the transmitter, and ends up in a log. A text that is no
     * JSON is not quoted at all, as the parser quotes what it stumbled over, which may be
     * a piece of the key; of a text that is JSON, the values of the private members are
     * taken out of what the parser says. The exception of the parser is no cause of what
     * is thrown, as it says the same.
     */
    static String whyNot(String text, ParseException ex) {
        Map<String, Object> json;
        try {
            json = JSONObjectUtils.parse(text);
        }
        catch (ParseException notJson) {
            return "it is no JSON object";
        }
        String reason = String.valueOf(ex.getMessage());
        List<String> secrets = new ArrayList<>();
        collectPrivate(json, secrets);
        // the longest first, so that none is left over as the rest of another
        secrets.sort((one, other) -> Integer.compare(other.length(), one.length()));
        for (String secret : secrets) {
            reason = reason.replace(secret, "(left out)");
        }
        return reason;
    }

    private static void collectPrivate(Object value, List<String> secrets) {
        if (value instanceof Map<?, ?> members) {
            members.forEach((name, member) -> {
                if (PRIVATE_MEMBERS.contains(name) && !(member instanceof Map<?, ?>)
                        && !(member instanceof Collection<?>)) {
                    String secret = String.valueOf(member);
                    if (!secret.isEmpty()) {
                        secrets.add(secret);
                    }
                }
                else {
                    // the keys of a set, and the other primes of an RSA key (oth)
                    collectPrivate(member, secrets);
                }
            });
        }
        else if (value instanceof Collection<?> values) {
            values.forEach((member) -> collectPrivate(member, secrets));
        }
    }

}
