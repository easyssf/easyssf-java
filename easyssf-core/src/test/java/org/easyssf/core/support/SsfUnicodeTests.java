package org.easyssf.core.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SsfUnicodeTests {

    private static final String PAIR = "\uD83D\uDE00";

    @Test
    void textWithASurrogateThatHasNoPairIsNotWellFormed() {
        assertThat(SsfUnicode.isWellFormed("a\uD800")).isFalse();
        assertThat(SsfUnicode.isWellFormed("\uDC00a")).isFalse();
        // a pair the wrong way round, and a high surrogate followed by another
        assertThat(SsfUnicode.isWellFormed("\uDE00\uD83D")).isFalse();
        assertThat(SsfUnicode.isWellFormed("\uD83D" + PAIR)).isFalse();
    }

    @Test
    void textWithPairedSurrogatesOrNoneIsWellFormed() {
        assertThat(SsfUnicode.isWellFormed(null)).isTrue();
        assertThat(SsfUnicode.isWellFormed("")).isTrue();
        assertThat(SsfUnicode.isWellFormed("jti-1 \u00e4 " + PAIR + PAIR)).isTrue();
    }

    @Test
    void unpairedSurrogatesAreEscapedAndEverythingElseIsLeftAsItIs() {
        String json = "{\"ack\":[\"" + PAIR + "\"]}";
        assertThat(SsfUnicode.escapeUnpairedSurrogates(json)).isSameAs(json);
        assertThat(SsfUnicode.escapeUnpairedSurrogates(null)).isNull();
        assertThat(SsfUnicode.escapeUnpairedSurrogates("{\"ack\":[\"\uD800\",\"" + PAIR + "\uDC01x\"]}"))
            .isEqualTo("{\"ack\":[\"\\uD800\",\"" + PAIR + "\\uDC01x\"]}");
    }

}
