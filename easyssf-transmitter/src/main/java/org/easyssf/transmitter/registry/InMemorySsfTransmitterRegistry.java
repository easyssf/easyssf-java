package org.easyssf.transmitter.registry;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.SsfTransmitters;

/**
 * Holds transmitters in memory by their issuer: the {@link SsfTransmitterResolver} and
 * {@link SsfTransmitterRegistrar} for transmitters that are known to this instance of the
 * application. What {@link SsfTransmitters} uses unless it is given others.
 */
public class InMemorySsfTransmitterRegistry implements SsfTransmitterResolver, SsfTransmitterRegistrar {

    private final Map<String, SsfTransmitter> transmitters = new ConcurrentHashMap<>();

    @Override
    public void register(SsfTransmitter transmitter) {
        SsfAssert.notNull(transmitter, "transmitter must not be null");
        SsfAssert.isTrue(this.transmitters.putIfAbsent(transmitter.getIssuer(), transmitter) == null,
                "There is a transmitter with the issuer " + transmitter.getIssuer() + " already");
    }

    @Override
    public Optional<SsfTransmitter> unregister(String issuer) {
        return Optional.ofNullable((issuer != null) ? this.transmitters.remove(issuer) : null);
    }

    @Override
    public Optional<SsfTransmitter> resolve(String issuer) {
        return Optional.ofNullable((issuer != null) ? this.transmitters.get(issuer) : null);
    }

    /**
     * @return the transmitters that are registered, in no particular order. The stream
     * reflects the registry as it is while it is read: one that is registered or
     * unregistered meanwhile may or may not be in it.
     */
    public Stream<SsfTransmitter> all() {
        return this.transmitters.values().stream();
    }

}
