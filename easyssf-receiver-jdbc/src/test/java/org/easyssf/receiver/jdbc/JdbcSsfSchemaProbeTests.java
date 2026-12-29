package org.easyssf.receiver.jdbc;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the probe of {@link JdbcSsfSchema#comparesIdentifiersExactly} is compared with: a
 * collation that takes one of them for the probe does not compare exactly.
 */
class JdbcSsfSchemaProbeTests {

    private static final String PROBE = "easyssf-probé-tail";

    private final List<String> variants = JdbcSsfSchema.probeVariants("-tail");

    @Test
    void collationThatFoldsTheCaseOfAsciiLettersOnlyIsFound() {
        // NOCASE of SQLite: A is a, and É is not é, so the probe in upper
        // case as a whole is another text for it and says nothing
        assertThat(this.variants).anyMatch((variant) -> foldAscii(variant).equals(foldAscii(PROBE)));
        assertThat(foldAscii(PROBE.toUpperCase(Locale.ROOT))).isNotEqualTo(foldAscii(PROBE));
    }

    @Test
    void collationThatFoldsCaseOrAccentsOrSpacesIsFound() {
        assertThat(this.variants).contains(PROBE.toUpperCase(Locale.ROOT), "easyssf-probe-tail", PROBE + " ")
            .doesNotContain(PROBE)
            .doesNotHaveDuplicates();
    }

    private static String foldAscii(String text) {
        StringBuilder folded = new StringBuilder();
        text.chars().forEach((c) -> folded.append((char) ((c >= 'A' && c <= 'Z') ? c + 32 : c)));
        return folded.toString();
    }

}
