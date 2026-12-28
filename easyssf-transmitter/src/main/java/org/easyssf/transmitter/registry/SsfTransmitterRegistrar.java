package org.easyssf.transmitter.registry;

import java.util.Optional;
import java.util.stream.Stream;

import org.easyssf.transmitter.SsfTransmitter;

/**
 * Takes transmitters in and out of service while the application runs: when a tenant is
 * set up, when its settings or its signing key change, when it leaves. The counterpart of
 * {@link SsfTransmitterResolver}, which finds what was registered;
 * {@link SsfTransmitters} is both.
 */
public interface SsfTransmitterRegistrar {

    /**
     * Registers a transmitter under its issuer: requests below that issuer are answered
     * by it from now on.
     * @param transmitter the transmitter
     * @throws IllegalArgumentException if a transmitter is registered with that issuer
     * already; {@link #unregister} it first to replace it
     */
    void register(SsfTransmitter transmitter);

    /**
     * Takes the transmitter with an issuer out of service: requests below that issuer are
     * no longer answered. The transmitter is not closed, and its streams and what waits
     * for them stay in the stores.
     * @param issuer the issuer of the transmitter
     * @return the transmitter, for the caller to close; empty if none was registered with
     * that issuer
     */
    Optional<SsfTransmitter> unregister(String issuer);

    /**
     * The transmitters that are in service here, for whoever has to reach them all: to
     * close them when the application stops, or to show them. In no particular order; one
     * that is registered or unregistered meanwhile may or may not be among them.
     * @return the transmitters that were registered and not unregistered. A registrar
     * that does not keep them, one that only passes them on, returns none, which is the
     * default
     */
    default Stream<SsfTransmitter> all() {
        return Stream.empty();
    }

}
