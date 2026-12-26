package org.easyssf.core.jdbc;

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

}
