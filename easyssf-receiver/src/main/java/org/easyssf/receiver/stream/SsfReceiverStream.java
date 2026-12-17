package org.easyssf.receiver.stream;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.support.SsfAssert;

/**
 * Holds the configuration of the stream this receiver gets its events from, once it is
 * known: after the {@link SsfStreamRegistrar} has registered or looked up the stream at
 * the transmitter.
 */
public class SsfReceiverStream {

    /**
     * How long SETs signed with the previous algorithm are accepted after the signing
     * algorithm of the stream was changed, unless {@link #setSigningAlgorithmTransition
     * set} otherwise.
     */
    public static final Duration DEFAULT_SIGNING_ALGORITHM_TRANSITION = Duration.ofMinutes(5);

    private volatile SsfStreamConfiguration configuration;

    private volatile PreviousSigningAlgorithm previousSigningAlgorithm;

    private volatile Duration signingAlgorithmTransition = DEFAULT_SIGNING_ALGORITHM_TRANSITION;

    private volatile Clock clock = Clock.systemUTC();

    /**
     * What SETs were signed with before the last change, and until when that is accepted.
     *
     * @param algorithm the previous algorithm, {@code null} if the stream had none: any
     * accepted algorithm was in use
     */
    private record PreviousSigningAlgorithm(String algorithm, Instant acceptedUntil) {
    }

    /**
     * The configuration of the stream, empty as long as it is not known.
     */
    public Optional<SsfStreamConfiguration> getConfiguration() {
        return Optional.ofNullable(this.configuration);
    }

    public void setConfiguration(SsfStreamConfiguration configuration) {
        this.configuration = configuration;
    }

    /**
     * The identifier of the stream, {@code null} as long as it is not known.
     */
    public String getStreamId() {
        SsfStreamConfiguration configuration = this.configuration;
        return (configuration != null) ? configuration.streamId() : null;
    }

    /**
     * The audiences of the SETs of the stream, empty as long as they are not known.
     */
    public List<String> getAudience() {
        SsfStreamConfiguration configuration = this.configuration;
        return (configuration != null) ? configuration.audience() : List.of();
    }

    /**
     * The JWS algorithms a SET of the stream may be signed with: the
     * {@code set_signing_alg} of the stream configuration (proposed for SSF 1.1,
     * openid/sharedsignals#355, "Signing Algorithm") and, for the
     * {@link #setSigningAlgorithmTransition transition period} after a
     * {@link #signingAlgorithmChanged change}, the one before it, which SETs issued
     * before the change and delivered after it are signed with.
     * @return the algorithms, empty if the stream is not known, has no
     * {@code set_signing_alg}, or had none before a change whose transition period has
     * not elapsed: the algorithms the receiver accepts are not narrowed down then
     */
    public List<String> getSetSigningAlgorithms() {
        SsfStreamConfiguration configuration = this.configuration;
        String current = (configuration != null) ? configuration.setSigningAlg() : null;
        if (current == null) {
            return List.of();
        }
        PreviousSigningAlgorithm previous = this.previousSigningAlgorithm;
        if (previous == null || !this.clock.instant().isBefore(previous.acceptedUntil())
                || current.equals(previous.algorithm())) {
            return List.of(current);
        }
        return (previous.algorithm() != null) ? List.of(current, previous.algorithm()) : List.of();
    }

    /**
     * Tells that the signing algorithm of the stream is being changed at the transmitter,
     * before the {@link #setConfiguration changed configuration} is set: SETs signed with
     * the previous algorithm are accepted for the {@link #setSigningAlgorithmTransition
     * transition period} from now on.
     * @param previousAlgorithm the {@code set_signing_alg} of the stream before the
     * change, {@code null} if it had none
     */
    public void signingAlgorithmChanged(String previousAlgorithm) {
        this.previousSigningAlgorithm = new PreviousSigningAlgorithm(previousAlgorithm,
                this.clock.instant().plus(this.signingAlgorithmTransition));
    }

    /**
     * Sets how long SETs signed with the previous algorithm are accepted after the
     * signing algorithm of the stream was changed,
     * {@link #DEFAULT_SIGNING_ALGORITHM_TRANSITION 5 minutes} by default. The proposal
     * leaves the period to the receiver, "for example based on the delivery latency it
     * expects from the Transmitter"; zero accepts the new algorithm only. Applies to
     * changes that follow.
     */
    public void setSigningAlgorithmTransition(Duration signingAlgorithmTransition) {
        SsfAssert.isTrue(signingAlgorithmTransition != null && !signingAlgorithmTransition.isNegative(),
                "signingAlgorithmTransition must not be negative");
        this.signingAlgorithmTransition = signingAlgorithmTransition;
    }

    public void setClock(Clock clock) {
        SsfAssert.notNull(clock, "clock must not be null");
        this.clock = clock;
    }

}
