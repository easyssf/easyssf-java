package org.easyssf.receiver.transmitter;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.receiver.set.IssuerRoutingSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetVerifier;
import org.easyssf.receiver.stream.SsfStreamVerification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The transmitters of a receiver, by name and by issuer. Most applications have one, the
 * {@link SsfRemoteTransmitter#DEFAULT_NAME default} one.
 */
public final class SsfRemoteTransmitters {

    private static final Logger logger = LoggerFactory.getLogger(SsfRemoteTransmitters.class);

    private final Map<String, SsfRemoteTransmitter> byName;

    private final Map<String, SsfRemoteTransmitter> byIssuer;

    private final IssuerRoutingSsfSetVerifier verifier;

    public SsfRemoteTransmitters(Collection<SsfRemoteTransmitter> transmitters) {
        SsfAssert.isTrue(transmitters != null && !transmitters.isEmpty(), "transmitters must not be empty");
        Map<String, SsfRemoteTransmitter> byName = new LinkedHashMap<>();
        Map<String, SsfRemoteTransmitter> byIssuer = new LinkedHashMap<>();
        Map<String, SsfSetVerifier> verifiers = new LinkedHashMap<>();
        for (SsfRemoteTransmitter transmitter : transmitters) {
            SsfAssert.isTrue(byName.put(transmitter.getName(), transmitter) == null,
                    "Two transmitters are named '" + transmitter.getName() + "'");
            SsfRemoteTransmitter sameIssuer = byIssuer.put(transmitter.getIssuer(), transmitter);
            SsfAssert.isTrue(sameIssuer == null,
                    "The transmitters '" + transmitter.getName() + "' and '"
                            + ((sameIssuer != null) ? sameIssuer.getName() : "") + "' have the same issuer "
                            + transmitter.getIssuer());
            verifiers.put(transmitter.getIssuer(), transmitter.getVerifier());
        }
        this.byName = Collections.unmodifiableMap(byName);
        this.byIssuer = Collections.unmodifiableMap(byIssuer);
        this.verifier = new IssuerRoutingSsfSetVerifier(verifiers);
    }

    public List<SsfRemoteTransmitter> all() {
        return List.copyOf(this.byName.values());
    }

    public Optional<SsfRemoteTransmitter> get(String name) {
        return Optional.ofNullable(this.byName.get(name));
    }

    public Optional<SsfRemoteTransmitter> byIssuer(String issuer) {
        return Optional.ofNullable(this.byIssuer.get(issuer));
    }

    /**
     * @return the transmitter if there is exactly one, else the default one if there is
     * one
     */
    public Optional<SsfRemoteTransmitter> primary() {
        if (this.byName.size() == 1) {
            return Optional.of(this.byName.values().iterator().next());
        }
        return get(SsfRemoteTransmitter.DEFAULT_NAME);
    }

    /**
     * The short name of a transmitter, for labels such as metric tags, where its issuer
     * would be long.
     * @return the name of the transmitter with the given issuer, or the issuer itself if
     * no transmitter has it
     */
    public String nameOf(String issuer) {
        SsfRemoteTransmitter transmitter = (issuer != null) ? this.byIssuer.get(issuer) : null;
        return (transmitter != null) ? transmitter.getName() : issuer;
    }

    /**
     * @return a verifier that verifies the SETs of every transmitter, by issuer
     */
    public SsfSetVerifier verifier() {
        return this.verifier;
    }

    /**
     * @return the stream verification of the transmitter with the given issuer,
     * {@code null} for an unknown issuer
     */
    public SsfStreamVerification streamVerification(String issuer) {
        SsfRemoteTransmitter transmitter = this.byIssuer.get(issuer);
        return (transmitter != null) ? transmitter.getStreamVerification() : null;
    }

    /**
     * @return the {@code critical_subject_members} the transmitter with the given issuer
     * declares in its metadata, empty if none or the issuer is unknown. The metadata is
     * the resolved one and is not retrieved for this: a transmitter that is given its JWK
     * Set URL and manages no stream has none, as the URL is there to do without metadata
     * discovery, and its critical members are not known then.
     */
    public List<String> criticalSubjectMembers(String issuer) {
        SsfRemoteTransmitter transmitter = this.byIssuer.get(issuer);
        if (transmitter == null || transmitter.getMetadataResolver() == null) {
            return List.of();
        }
        return transmitter.getMetadataResolver()
            .getResolvedMetadata()
            .map(SsfTransmitterMetadata::criticalSubjectMembers)
            .orElse(List.of());
    }

    /**
     * @return the issuers the transmitter with the given issuer is responsible for
     * ({@link SsfRemoteTransmitter#getSubjectIssuers()}), empty for an unknown issuer
     */
    public Set<String> subjectIssuers(String issuer) {
        SsfRemoteTransmitter transmitter = (issuer != null) ? this.byIssuer.get(issuer) : null;
        return (transmitter != null) ? transmitter.getSubjectIssuers() : Set.of();
    }

    /**
     * @return the {@code Authorization} header the transmitter with the given issuer has
     * to send to the push endpoint, {@code null} if none is expected or the issuer is
     * unknown
     */
    public String pushAuthorizationHeader(String issuer) {
        SsfRemoteTransmitter transmitter = this.byIssuer.get(issuer);
        return (transmitter != null) ? transmitter.getPushAuthorizationHeader() : null;
    }

    /**
     * Starts the background work of every transmitter.
     */
    public void start() {
        this.byName.values().forEach(SsfRemoteTransmitter::start);
    }

    /**
     * Stops the background work of every transmitter. A transmitter that fails to stop
     * does not keep the others from stopping.
     */
    public void stop() {
        for (SsfRemoteTransmitter transmitter : this.byName.values()) {
            try {
                transmitter.stop();
            }
            catch (RuntimeException ex) {
                logger.warn("Could not stop the SSF transmitter " + transmitter + ": " + ex);
            }
        }
    }

}
