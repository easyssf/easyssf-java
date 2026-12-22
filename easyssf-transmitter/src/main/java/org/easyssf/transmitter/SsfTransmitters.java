package org.easyssf.transmitter;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.easyssf.core.support.SsfAssert;

/**
 * The transmitters of an application by their issuer. Most applications have one. An
 * application with tenants has one for each: every tenant is an issuer of its own, with
 * its metadata, its signing key, the events it supports and its streams, reached under a
 * host or a path of its own (SSF 1.0, section 7.2), while the stores, the queue and what
 * pushes may be shared. Transmitters may be added and removed while the application runs.
 */
public final class SsfTransmitters {

    private final Map<String, SsfTransmitter> transmitters = new ConcurrentHashMap<>();

    public static SsfTransmitters of(SsfTransmitter... transmitters) {
        SsfTransmitters registry = new SsfTransmitters();
        for (SsfTransmitter transmitter : transmitters) {
            registry.add(transmitter);
        }
        return registry;
    }

    /**
     * @throws IllegalArgumentException if there is a transmitter with that issuer already
     */
    public void add(SsfTransmitter transmitter) {
        SsfAssert.notNull(transmitter, "transmitter must not be null");
        SsfAssert.isTrue(this.transmitters.putIfAbsent(transmitter.getIssuer(), transmitter) == null,
                "There is a transmitter with the issuer " + transmitter.getIssuer() + " already");
    }

    /**
     * Removes the transmitter with the issuer; it is not closed.
     * @return the transmitter, empty if there was none
     */
    public Optional<SsfTransmitter> remove(String issuer) {
        return Optional.ofNullable((issuer != null) ? this.transmitters.remove(issuer) : null);
    }

    public Optional<SsfTransmitter> forIssuer(String issuer) {
        return Optional.ofNullable((issuer != null) ? this.transmitters.get(issuer) : null);
    }

    public List<SsfTransmitter> all() {
        return List.copyOf(this.transmitters.values());
    }

}
