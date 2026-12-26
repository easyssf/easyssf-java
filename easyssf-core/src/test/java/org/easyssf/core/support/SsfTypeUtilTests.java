package org.easyssf.core.support;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SsfTypeUtilTests {

    private static final Map<String, Object> MEMBERS = Map.of("text", "value", "blank", "  ", "number", 7, "uri",
            "https://tr.example/streams", "list", Arrays.asList("a", 1, null, "b"), "object", Map.of("a", "b"));

    @Test
    void memberOfAnotherTypeThanExpectedReadsAsAbsent() {
        assertThat(SsfTypeUtil.string(MEMBERS, "number")).isNull();
        assertThat(SsfTypeUtil.string(MEMBERS, "blank")).isNull();
        assertThat(SsfTypeUtil.string(MEMBERS, "missing")).isNull();
        assertThat(SsfTypeUtil.string(null, "text")).isNull();
        assertThat(SsfTypeUtil.uri(MEMBERS, "number")).isNull();
        assertThat(SsfTypeUtil.uri(MEMBERS, "blank")).isNull();
        assertThat(SsfTypeUtil.strings(MEMBERS, "text")).isEmpty();
        assertThat(SsfTypeUtil.strings(MEMBERS, "missing")).isEmpty();
        assertThat(SsfTypeUtil.strings((Object) null)).isEmpty();
    }

    @Test
    void stringThatIsNoUriIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> SsfTypeUtil.uri(Map.of("uri", "not a uri"), "uri"));
    }

    @Test
    void valueThatIsNoObjectIsNoMap() {
        assertThatExceptionOfType(ClassCastException.class).isThrownBy(() -> SsfTypeUtil.asMap("text").size());
    }

    @Test
    void membersOfTheExpectedTypeAreRead() {
        assertThat(SsfTypeUtil.string(MEMBERS, "text")).isEqualTo("value");
        assertThat(SsfTypeUtil.uri(MEMBERS, "uri")).isEqualTo(URI.create("https://tr.example/streams"));
        // without the elements that are no strings
        assertThat(SsfTypeUtil.strings(MEMBERS, "list")).containsExactly("a", "b");
        assertThat(SsfTypeUtil.strings(List.of("x"))).containsExactly("x");
        assertThat(SsfTypeUtil.asMap(MEMBERS.get("object"))).containsEntry("a", "b");
    }

}
