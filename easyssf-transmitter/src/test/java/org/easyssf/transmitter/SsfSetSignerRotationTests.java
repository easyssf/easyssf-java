package org.easyssf.transmitter;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyOperation;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Changing the key SETs are signed with: a SET is verified with the key its {@code kid}
 * names in the JWK Set, also when another key signs by now.
 */
class SsfSetSignerRotationTests {

    private static final Map<String, Object> CLAIMS = Map.of("iss", "https://transmitter.example", "jti", "1");

    /**
     * Verifies a SET as a receiver does: with the key of the JWK Set that its header
     * names.
     */
    private static boolean verifies(NimbusSsfSetSigner signer, String encodedSet) throws Exception {
        SignedJWT set = SignedJWT.parse(encodedSet);
        JWK key = JWKSet.parse(signer.jwkSet()).getKeyByKeyId(set.getHeader().getKeyID());
        if (key == null) {
            return false;
        }
        return (key instanceof ECKey ecKey) ? set.verify(new ECDSAVerifier(ecKey))
                : set.verify(new RSASSAVerifier((RSAKey) key));
    }

    /**
     * RFC 7517, section 4.3: key_ops says what a key is for, and a receiver that goes by
     * it, Web Crypto for instance, does not verify with a key that says sign.
     */
    @Test
    @SuppressWarnings("unchecked")
    void publishedKeysSayVerifyWhereTheKeyThatSignsSaysSign() throws Exception {
        RSAKey first = new RSAKey.Builder(NimbusSsfSetSigner.generateKey()).keyOperations(Set.of(KeyOperation.SIGN))
            .build();
        ECKey second = new ECKeyGenerator(Curve.P_256).keyID("second")
            .keyOperations(Set.of(KeyOperation.SIGN, KeyOperation.VERIFY))
            .generate();
        ECKey plain = new ECKeyGenerator(Curve.P_256).keyID("plain").generate();
        ECKey publicOnly = new ECKeyGenerator(Curve.P_256).keyID("public")
            .keyOperations(Set.of(KeyOperation.VERIFY))
            .generate()
            .toPublicJWK();
        NimbusSsfSetSigner signer = new NimbusSsfSetSigner(first, JWSAlgorithm.RS256, List.of(publicOnly, plain));
        signer.rotate(second);

        Map<String, Map<String, Object>> published = new HashMap<>();
        for (Map<String, Object> key : (List<Map<String, Object>>) signer.jwkSet().get("keys")) {
            published.put((String) key.get("kid"), key);
            assertThat(key).doesNotContainKeys("d", "p", "q");
        }
        // the key that signs, and the one that signed before
        assertThat(published.get("second")).containsEntry("key_ops", List.of("verify"));
        assertThat(published.get(first.getKeyID())).containsEntry("key_ops", List.of("verify"));
        // what was given as a public key is published as it is, and a key that says
        // nothing still says nothing
        assertThat(published.get("public")).containsEntry("key_ops", List.of("verify"));
        assertThat(published.get("plain")).doesNotContainKey("key_ops");
        assertThat(verifies(signer, signer.sign(CLAIMS))).isTrue();
    }

    @Test
    void publicKeysWithNoAllowedOperationsKeepAnEmptyList() throws Exception {
        ECKey signing = new ECKeyGenerator(Curve.P_256).keyID("signing").generate();
        ECKey derive = new ECKeyGenerator(Curve.P_256).keyID("derive")
            .keyOperations(Set.of(KeyOperation.DERIVE_KEY, KeyOperation.DERIVE_BITS))
            .generate();
        ECKey empty = new ECKeyGenerator(Curve.P_256).keyID("empty").keyOperations(Set.of()).generate();
        NimbusSsfSetSigner signer = NimbusSsfSetSigner.of(new JWKSet(List.of(signing, derive, empty)));

        JWKSet keys = JWKSet.parse(signer.jwkSet());
        assertThat(keys.getKeyByKeyId("derive").getKeyOperations()).isEmpty();
        assertThat(keys.getKeyByKeyId("empty").getKeyOperations()).isEmpty();
        assertThat(keys.getKeyByKeyId("signing").getKeyOperations()).isNull();
    }

    @Test
    void refusesAKeyWhoseOperationsExcludeSigning() throws Exception {
        RSAKey decrypt = new RSAKey.Builder(NimbusSsfSetSigner.generateKey())
            .keyOperations(Set.of(KeyOperation.DECRYPT))
            .build();
        assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.ofJwk(decrypt.toJSONString()));
    }

    @Test
    void refusesRotationToAVerificationOnlyKey() throws Exception {
        ECKey signing = new ECKeyGenerator(Curve.P_256).keyID("signing")
            .keyOperations(Set.of(KeyOperation.SIGN))
            .generate();
        NimbusSsfSetSigner signer = NimbusSsfSetSigner.ofJwk(signing.toJSONString());
        ECKey verify = new ECKeyGenerator(Curve.P_256).keyID("verify")
            .keyOperations(Set.of(KeyOperation.VERIFY))
            .generate();
        assertThatIllegalArgumentException().isThrownBy(() -> signer.rotate(verify));
        assertThat(signer.keyId()).isEqualTo("signing");
    }

    @Test
    void publicPartsOfSigningKeysAreForVerification() throws Exception {
        ECKey first = new ECKeyGenerator(Curve.P_256).keyID("first")
            .keyOperations(Set.of(KeyOperation.SIGN))
            .generate();
        RSAKey next = new RSAKey.Builder(NimbusSsfSetSigner.generateKey()).keyOperations(Set.of(KeyOperation.SIGN))
            .build();
        NimbusSsfSetSigner signer = NimbusSsfSetSigner.of(new JWKSet(List.of(first, next)));
        String before = signer.sign(CLAIMS);
        JWKSet original = JWKSet.parse(signer.jwkSet());
        signer.rotate(next);
        String after = signer.sign(CLAIMS);
        for (JWKSet published : List.of(original, JWKSet.parse(signer.jwkSet()))) {
            assertThat(published.getKeys()).hasSize(2).noneMatch(JWK::isPrivate);
            for (JWK key : published.getKeys()) {
                assertThat(key.getKeyOperations()).as(key.getKeyID()).containsExactly(KeyOperation.VERIFY);
            }
        }
        assertThat(first.getKeyOperations()).containsExactly(KeyOperation.SIGN);
        assertThat(next.getKeyOperations()).containsExactly(KeyOperation.SIGN);
        assertThat(verifies(signer, before)).isTrue();
        assertThat(verifies(signer, after)).isTrue();
    }

    @Test
    void refusesEncryptionKeysWhenLoadingAndRotatingTheSigningKey() throws Exception {
        ECKey signing = new ECKeyGenerator(Curve.P_256).keyID("signing").keyUse(KeyUse.SIGNATURE).generate();
        NimbusSsfSetSigner signer = NimbusSsfSetSigner.ofJwk(signing.toJSONString());
        ECKey ec = new ECKeyGenerator(Curve.P_256).keyID("ec").keyUse(KeyUse.ENCRYPTION).generate();
        RSAKey rsa = new RSAKey.Builder(NimbusSsfSetSigner.generateKey()).keyUse(KeyUse.ENCRYPTION).build();
        for (JWK key : List.of(ec, rsa)) {
            assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.ofJwk(key.toJSONString()))
                .withMessageContaining("sig");
            assertThatIllegalArgumentException().isThrownBy(() -> signer.rotate(key)).withMessageContaining("sig");
            assertThat(signer.keyId()).isEqualTo("signing");
        }
    }

    @Test
    void keyThatIsNeitherRsaNorEcAndAlgorithmOfAnotherKeyTypeAreRefused() throws Exception {
        // RFC 8037, appendix A.1: an Ed25519 key. Its signer in Nimbus needs Google Tink
        String okp = "{\"kty\":\"OKP\",\"crv\":\"Ed25519\",\"kid\":\"ed-1\","
                + "\"d\":\"nWGxne_9WmC6hEr0kuwsxERJxWl7MmkZcDusAxyuf2A\","
                + "\"x\":\"11qYAYKxCrfVS_7TyWQHOg7hcvPapiMlrwIaaPcHURo\"}";
        assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.ofJwk(okp))
            .withMessageContaining("RSA or an EC key")
            .withMessageContaining("OKP");
        ECKey ec = new ECKeyGenerator(Curve.P_256).keyID("ec-1").generate();
        assertThatIllegalArgumentException().isThrownBy(() -> new NimbusSsfSetSigner(ec, JWSAlgorithm.RS256))
            .withMessageContaining("RS256");
        assertThatIllegalArgumentException().isThrownBy(() -> new NimbusSsfSetSigner(ec, JWSAlgorithm.ES384))
            .withMessageContaining("ES384");
    }

    /**
     * What is wrong with a key ends up in a log. A parser quotes what it stumbled over,
     * and in a file that is no JSON that may be a piece of the private key.
     */
    @Test
    void reasonAKeyCannotBeReadHasNothingOfThePrivateKey() {
        // no JSON: a quote is missing, and the parser would name what follows
        String broken = "{\"kty\":\"EC\",\"d\":pr1vate-scalar-of-the-key}";
        assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.ofJwk(broken))
            .withMessage("Not a JWK: it is no JSON object")
            .withNoCause();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> NimbusSsfSetSigner.ofJwkSet("{\"keys\":[" + broken + "]}"))
            .withMessage("Not a JWK Set: it is no JSON object")
            .withNoCause();
        // JSON: the parser names the key type it does not know, which is here what a
        // private member holds as well
        assertThatIllegalArgumentException()
            .isThrownBy(() -> NimbusSsfSetSigner.ofJwk("{\"kty\":\"pr1vate-scalar\",\"d\":\"pr1vate-scalar\"}"))
            .withMessageStartingWith("Not a JWK: ")
            .withMessageContaining("(left out)")
            .withMessageNotContaining("pr1vate-scalar")
            .withNoCause();
        // and what is not private is still said
        assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.ofJwk("{\"kty\":\"none\"}"))
            .withMessageContaining("none");
    }

    /**
     * The keys as a file or a secret holds them: what is no key, or no key to sign with,
     * is refused with a reason, whatever framework reads the file.
     */
    @Test
    void signerIsReadFromAJwkAndFromAJwkSet() throws Exception {
        assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.ofJwk("{\"kty\":\"none\"}"))
            .withMessageContaining("Not a JWK");
        assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.ofJwk("not json"));
        assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.ofJwk(" "));
        assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.ofJwkSet("{\"keys\":\"none\"}"))
            .withMessageContaining("Not a JWK Set");
        ECKey ec = new ECKeyGenerator(Curve.P_256).keyID("ec-1").generate();
        RSAKey rsa = NimbusSsfSetSigner.generateKey();
        // public keys only: nothing to sign with
        assertThatIllegalArgumentException()
            .isThrownBy(() -> NimbusSsfSetSigner.ofJwkSet(new JWKSet(List.of(ec.toPublicJWK())).toString(true)));

        NimbusSsfSetSigner one = NimbusSsfSetSigner.ofJwk(ec.toJSONString());
        assertThat(one.keyId()).isEqualTo("ec-1");
        assertThat(SignedJWT.parse(one.sign(Map.of("iss", "https://transmitter.example")))
            .verify(new ECDSAVerifier(ec.toECPublicKey()))).isTrue();

        NimbusSsfSetSigner several = NimbusSsfSetSigner
            .ofJwkSet(new JWKSet(List.of(rsa, ec.toPublicJWK())).toString(false));
        assertThat(several.keyId()).isEqualTo(rsa.getKeyID());
        assertThat(several.publishedKeyIds()).containsExactlyInAnyOrder(rsa.getKeyID(), "ec-1");
    }

    @Test
    void keysWithoutAKeyIdOrWithTheSameOneAreRefused() throws Exception {
        RSAKey first = NimbusSsfSetSigner.generateKey();
        RSAKey sameId = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).keyID(first.getKeyID()).generate();
        RSAKey noId = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).generate();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new NimbusSsfSetSigner(first, JWSAlgorithm.RS256, List.of(sameId)));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new NimbusSsfSetSigner(first, JWSAlgorithm.RS256, List.of(noId)));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new NimbusSsfSetSigner(first).rotate(first.toPublicJWK()));
        assertThatIllegalArgumentException().isThrownBy(() -> NimbusSsfSetSigner.of(new JWKSet(first.toPublicJWK())));
    }

    @Test
    void privateKeysAreNeverPublished() throws Exception {
        RSAKey first = NimbusSsfSetSigner.generateKey();
        RSAKey second = NimbusSsfSetSigner.generateKey();
        NimbusSsfSetSigner signer = new NimbusSsfSetSigner(first, JWSAlgorithm.RS256, List.of(second));
        signer.rotate(NimbusSsfSetSigner.generateKey());
        assertThat(JWKSet.parse(signer.jwkSet()).getKeys()).hasSize(3).noneMatch(JWK::isPrivate);
    }

    @Test
    void setSignedBeforeTheKeyChangedIsStillVerified() throws Exception {
        RSAKey first = NimbusSsfSetSigner.generateKey();
        NimbusSsfSetSigner signer = new NimbusSsfSetSigner(first);
        String old = signer.sign(CLAIMS);
        assertThat(SignedJWT.parse(old).getHeader().getKeyID()).isEqualTo(first.getKeyID());

        RSAKey second = NimbusSsfSetSigner.generateKey();
        signer.rotate(second);
        String recent = signer.sign(CLAIMS);
        assertThat(signer.keyId()).isEqualTo(second.getKeyID());
        assertThat(SignedJWT.parse(recent).getHeader().getKeyID()).isEqualTo(second.getKeyID());
        assertThat(signer.publishedKeyIds()).containsExactly(second.getKeyID(), first.getKeyID());
        // a SET that waited in the outbox while the key changed
        assertThat(verifies(signer, old)).isTrue();
        assertThat(verifies(signer, recent)).isTrue();

        // retired when its SETs are gone: from then on it verifies nothing
        assertThat(signer.retire(first.getKeyID())).isTrue();
        assertThat(signer.retire(first.getKeyID())).isFalse();
        assertThat(verifies(signer, old)).isFalse();
        assertThat(verifies(signer, recent)).isTrue();
        // the key that signs stays
        assertThat(signer.retire(second.getKeyID())).isFalse();
        assertThat(verifies(signer, signer.sign(CLAIMS))).isTrue();
    }

    @Test
    void keyIsPublishedBeforeItSignsAndMayBeOfAnotherKind() throws Exception {
        RSAKey first = NimbusSsfSetSigner.generateKey();
        ECKey next = new ECKeyGenerator(Curve.P_384).keyID("next").generate();
        NimbusSsfSetSigner signer = new NimbusSsfSetSigner(first, JWSAlgorithm.RS256, List.of(next));
        assertThat(signer.publishedKeyIds()).containsExactly(first.getKeyID(), "next");

        signer.rotate(next);
        String set = signer.sign(CLAIMS);
        assertThat(SignedJWT.parse(set).getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.ES384);
        // listed once, now as the key that signs
        assertThat(signer.publishedKeyIds()).containsExactly("next", first.getKeyID());
        assertThat(verifies(signer, set)).isTrue();
    }

    @Test
    void firstPrivateKeyOfAJwkSetSignsAndAllArePublished() throws Exception {
        RSAKey retired = NimbusSsfSetSigner.generateKey();
        RSAKey current = NimbusSsfSetSigner.generateKey();
        // as a file for all instances: the key before as its public part, the current
        // one with its private part
        NimbusSsfSetSigner signer = NimbusSsfSetSigner.of(new JWKSet(List.of(retired.toPublicJWK(), current)));
        assertThat(signer.keyId()).isEqualTo(current.getKeyID());
        assertThat(signer.publishedKeyIds()).containsExactly(current.getKeyID(), retired.getKeyID());
        assertThat(verifies(signer, signer.sign(CLAIMS))).isTrue();
        // and a SET of the key before, signed by another instance
        assertThat(verifies(signer, new NimbusSsfSetSigner(retired).sign(CLAIMS))).isTrue();
    }

}
