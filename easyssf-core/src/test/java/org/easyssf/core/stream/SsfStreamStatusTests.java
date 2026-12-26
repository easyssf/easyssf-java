package org.easyssf.core.stream;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SsfStreamStatusTests {

    @Test
    void statusThatIsNoneOfTheSpecificationHasNoState() {
        // what a transmitter said stays readable, and counts as none of the three
        for (String status : new String[] { "sleeping", "ENABLED", "", null }) {
            SsfStreamStatus unknown = new SsfStreamStatus("stream-1", status, null);
            assertThat(unknown.status()).isEqualTo(status);
            assertThat(unknown.state()).isNull();
            assertThat(unknown.isEnabled()).isFalse();
            assertThat(unknown.isPaused()).isFalse();
            assertThat(unknown.isDisabled()).isFalse();
            assertThat(SsfStreamState.from(status)).isNull();
        }
    }

    @Test
    void statusOfTheSpecificationIsItsState() {
        // SSF 1.0, section 8.1.2
        assertThat(new SsfStreamStatus("stream-1", "enabled", null).state()).isEqualTo(SsfStreamState.ENABLED);
        assertThat(new SsfStreamStatus("stream-1", "enabled", null).isEnabled()).isTrue();
        assertThat(new SsfStreamStatus("stream-1", "paused", "maintenance").isPaused()).isTrue();
        assertThat(new SsfStreamStatus("stream-1", "disabled", null).isDisabled()).isTrue();
        assertThat(new SsfStreamStatus("stream-1", "disabled", null).isEnabled()).isFalse();
        for (SsfStreamState state : SsfStreamState.values()) {
            assertThat(SsfStreamState.from(state.value())).isEqualTo(state);
        }
        assertThat(SsfStreamState.names()).containsExactly(SsfStreamStatus.ENABLED, SsfStreamStatus.PAUSED,
                SsfStreamStatus.DISABLED);
    }

    @Test
    void statusIsReadFromTheMembersOfAResponseAndWrittenBack() {
        // SSF 1.0, section 8.1.2.1
        Map<String, Object> claims = Map.of("stream_id", "stream-1", "status", "paused", "reason", "maintenance");
        SsfStreamStatus status = SsfStreamStatus.from(claims);
        assertThat(status).isEqualTo(new SsfStreamStatus("stream-1", "paused", "maintenance"));
        assertThat(status.claims()).isEqualTo(claims);
        assertThat(new SsfStreamStatus("stream-1", "enabled", null).claims()).containsOnlyKeys("stream_id", "status");

        // lenient: what is no string is not there, and nothing is checked
        SsfStreamStatus odd = SsfStreamStatus.from(Map.of("stream_id", 7, "status", "sleeping", "reason", List.of()));
        assertThat(odd.streamId()).isNull();
        assertThat(odd.status()).isEqualTo("sleeping");
        assertThat(odd.reason()).isNull();
        assertThat(SsfStreamStatus.from(null)).isNull();
    }

}
