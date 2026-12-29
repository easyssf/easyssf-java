package org.easyssf.core.jdbc;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SsfJdbcKeysTests {

    @Test
    void partsThatMakeTheSameTextAreKeptApart() {
        assertThat(SsfJdbcKeys.of("ab", "c")).isNotEqualTo(SsfJdbcKeys.of("a", "bc"));
        assertThat(SsfJdbcKeys.of("a", "b")).isNotEqualTo(SsfJdbcKeys.of("b", "a"));
        assertThat(SsfJdbcKeys.of("A")).isNotEqualTo(SsfJdbcKeys.of("a"));
    }

    @Test
    void keyIsTheSameForTheSamePartsAndLowerCaseHex() {
        assertThat(SsfJdbcKeys.of("https://issuer.example", "acme"))
            .isEqualTo(SsfJdbcKeys.of("https://issuer.example", "acme"))
            .matches("[0-9a-f]{64}");
        // the length of each part and the part
        assertThat(SsfJdbcKeys.of("ab", "c")).isEqualTo(SsfJdbcKeys.ofText("2:ab1:c"));
    }

    @Test
    void keyOfATextIsItsSha256() {
        assertThat(SsfJdbcKeys.ofText("abc"))
            .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void textsThatDifferInASurrogateWithoutItsPairHaveTwoKeys() {
        // String.getBytes writes '?' for each of them
        assertThat(SsfJdbcKeys.ofText("a\uD800")).isNotEqualTo(SsfJdbcKeys.ofText("a\uD801"))
            .isNotEqualTo(SsfJdbcKeys.ofText("a?"))
            .isNotEqualTo(SsfJdbcKeys.ofText("a\uDC00"));
        assertThat(SsfJdbcKeys.of("a\uD800")).isNotEqualTo(SsfJdbcKeys.of("a?"));
        // text that is Unicode has the key it had, a pair of surrogates among it
        assertThat(SsfJdbcKeys.ofText("a\uD83D\uDD11"))
            .isEqualTo(java.util.HexFormat.of().formatHex(sha256("a\uD83D\uDD11".getBytes(StandardCharsets.UTF_8))));
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        }
        catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

}
