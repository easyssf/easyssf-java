package org.easyssf.receiver.stream;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;

import org.easyssf.core.stream.SsfStreamConfiguration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which algorithms the SETs of a stream may be signed with while its
 * {@code set_signing_alg} changes (proposed for SSF 1.1, openid/sharedsignals#355).
 */
class SsfReceiverStreamTests {

    private final MutableClock clock = new MutableClock();

    private final SsfReceiverStream receiverStream = new SsfReceiverStream();

    SsfReceiverStreamTests() {
        this.receiverStream.setClock(this.clock);
    }

    @Test
    void noAlgorithmIsRequiredWhileTheStreamIsUnknownOrHasNone() {
        assertThat(this.receiverStream.getSetSigningAlgorithms()).isEmpty();
        this.receiverStream.setConfiguration(stream(null));
        assertThat(this.receiverStream.getSetSigningAlgorithms()).isEmpty();
    }

    @Test
    void previousAlgorithmIsAcceptedForTheTransitionPeriodOnly() {
        this.receiverStream.setConfiguration(stream("RS256"));
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("RS256");

        this.receiverStream.signingAlgorithmChanged("RS256");
        this.receiverStream.setConfiguration(stream("PS256"));
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS256", "RS256");

        this.clock.advance(SsfReceiverStream.DEFAULT_SIGNING_ALGORITHM_TRANSITION.minusSeconds(1));
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS256", "RS256");
        this.clock.advance(Duration.ofSeconds(1));
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS256");
    }

    @Test
    void transitionOfZeroAcceptsTheNewAlgorithmOnly() {
        this.receiverStream.setSigningAlgorithmTransition(Duration.ZERO);
        this.receiverStream.signingAlgorithmChanged("RS256");
        this.receiverStream.setConfiguration(stream("PS256"));
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS256");
    }

    @Test
    void streamThatHadNoAlgorithmRequiresNoneForTheTransitionPeriod() {
        // SETs queued before the change are signed with whatever the transmitter used
        this.receiverStream.signingAlgorithmChanged(null);
        this.receiverStream.setConfiguration(stream("PS256"));
        assertThat(this.receiverStream.getSetSigningAlgorithms()).isEmpty();
        this.clock.advance(SsfReceiverStream.DEFAULT_SIGNING_ALGORITHM_TRANSITION);
        assertThat(this.receiverStream.getSetSigningAlgorithms()).containsExactly("PS256");
    }

    private static SsfStreamConfiguration stream(String setSigningAlg) {
        return new SsfStreamConfiguration((setSigningAlg != null)
                ? Map.of("stream_id", "stream-1", "set_signing_alg", setSigningAlg) : Map.of("stream_id", "stream-1"));
    }

    static final class MutableClock extends Clock {

        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration duration) {
            this.now = this.now.plus(duration);
        }

        @Override
        public Instant instant() {
            return this.now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

    }

}
