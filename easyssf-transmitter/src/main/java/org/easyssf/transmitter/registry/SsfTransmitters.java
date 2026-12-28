package org.easyssf.transmitter.registry;

import java.util.Optional;
import java.util.stream.Stream;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.SsfTransmitter;

/**
 * The transmitters of an application: the one object to find a transmitter by its issuer
 * and to take transmitters in and out of service, whatever is behind it. Most
 * applications have one transmitter. An application with tenants has one for each: every
 * tenant is an issuer of its own, with its settings, its signing key and its streams,
 * reached under a host or a path of its own (SSF 1.0, section 7.2), while the stores, the
 * outbox and what pushes may be shared.
 *
 * <p>
 * By default the transmitters are held in memory
 * ({@link InMemorySsfTransmitterRegistry}). An application that keeps its tenants
 * elsewhere gives its own {@link SsfTransmitterResolver} and
 * {@link SsfTransmitterRegistrar}, which this delegates to: one that resolves tenants
 * from a database, one that tells the other instances of the application of a change.
 */
public final class SsfTransmitters implements SsfTransmitterResolver, SsfTransmitterRegistrar {

    private final SsfTransmitterResolver resolver;

    private final SsfTransmitterRegistrar registrar;

    /**
     * Transmitters held in memory.
     */
    public SsfTransmitters() {
        this(new InMemorySsfTransmitterRegistry());
    }

    private SsfTransmitters(InMemorySsfTransmitterRegistry registry) {
        this(registry, registry);
    }

    /**
     * @param resolver finds the transmitter with an issuer
     * @param registrar takes transmitters in and out of service; what it registers the
     * resolver has to find
     */
    public SsfTransmitters(SsfTransmitterResolver resolver, SsfTransmitterRegistrar registrar) {
        SsfAssert.notNull(resolver, "resolver must not be null");
        SsfAssert.notNull(registrar, "registrar must not be null");
        this.resolver = resolver;
        this.registrar = registrar;
    }

    /**
     * @return the given transmitters, held in memory
     */
    public static SsfTransmitters of(SsfTransmitter... transmitters) {
        SsfTransmitters registry = new SsfTransmitters();
        for (SsfTransmitter transmitter : transmitters) {
            registry.register(transmitter);
        }
        return registry;
    }

    @Override
    public void register(SsfTransmitter transmitter) {
        this.registrar.register(transmitter);
    }

    @Override
    public Optional<SsfTransmitter> unregister(String issuer) {
        return this.registrar.unregister(issuer);
    }

    @Override
    public Optional<SsfTransmitter> resolve(String issuer) {
        return this.resolver.resolve(issuer);
    }

    /**
     * The transmitters that are in service, as the {@link SsfTransmitterRegistrar} behind
     * this knows them: all of them where they are held in memory. Not closed by this;
     * whoever made a transmitter closes it.
     */
    @Override
    public Stream<SsfTransmitter> all() {
        return this.registrar.all();
    }

}
