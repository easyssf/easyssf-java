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

    @Test
    void storableReplacesWhatADatabaseDoesNotKeep() {
        assertThat(SsfUnicode.storable(null)).isNull();
        String fine = "jti 'a\tb' \uD83D\uDE00 \u00e9";
        assertThat(SsfUnicode.storable(fine)).isSameAs(fine);
        assertThat(SsfUnicode.storable("a\u0000b")).isEqualTo("a\uFFFDb");
        assertThat(SsfUnicode.storable("\uD800a\uDC00")).isEqualTo("\uFFFDa\uFFFD");
        assertThat(SsfUnicode.storable("a\uD83D")).isEqualTo("a\uFFFD");
        assertThat(SsfUnicode.storable("\u0000\uD83D\uDE00\uDE00")).isEqualTo("\uFFFD\uD83D\uDE00\uFFFD");
    }

}
