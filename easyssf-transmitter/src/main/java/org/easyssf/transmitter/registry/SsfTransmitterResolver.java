package org.easyssf.transmitter.registry;

import java.util.Optional;

import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.SsfTransmitters;

/**
 * Finds the transmitter with an issuer. An application with one transmitter, or a handful
 * that are known when it starts, uses {@link SsfTransmitters}. One with many tenants, or
 * tenants that come and go, resolves them itself: from a database, building the
 * transmitter of a tenant when it is first asked for.
 *
 * <p>
 * The endpoints ask once or twice for every request, so an implementation that looks
 * something up keeps what it found.
 */
@FunctionalInterface
public interface SsfTransmitterResolver {

    /**
     * @param issuer the issuer of a transmitter as its settings have it: an https URL
     * without a slash at its end, with the port only if it is not 443
     * @return the transmitter, empty if there is none with that issuer
     */
    Optional<SsfTransmitter> resolve(String issuer);

}
