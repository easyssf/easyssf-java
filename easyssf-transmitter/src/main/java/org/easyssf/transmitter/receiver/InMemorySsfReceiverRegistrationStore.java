package org.easyssf.transmitter.receiver;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import org.easyssf.core.support.SsfAssert;

/**
 * {@link SsfReceiverRegistrationStore} that keeps the registrations in memory.
 */
public class InMemorySsfReceiverRegistrationStore implements SsfReceiverRegistrationStore {

    /** a lock rather than synchronized, which pins virtual threads before JDK 24 */
    private final ReentrantLock lock = new ReentrantLock();

    /** by issuer, then by the name of the receiver */
    private final Map<String, Map<String, SsfReceiverRegistration>> registrations = new LinkedHashMap<>();

    @Override
    public Optional<SsfReceiverRegistration> findByName(String issuer, String name) {
        this.lock.lock();
        try {
            return Optional.ofNullable(this.registrations.getOrDefault(issuer, Map.of()).get(name));
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Optional<SsfReceiverRegistration> findByClientId(String issuer, String clientId) {
        if (clientId == null) {
            return Optional.empty();
        }
        return findAll(issuer).stream()
            .filter((registration) -> clientId.equals(registration.clientId().orElse(null)))
            .findFirst();
    }

    @Override
    public List<SsfReceiverRegistration> findAll(String issuer) {
        this.lock.lock();
        try {
            return List.copyOf(this.registrations.getOrDefault(issuer, Map.of()).values());
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public void save(String issuer, SsfReceiverRegistration registration) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(registration, "registration must not be null");
        this.lock.lock();
        try {
            Map<String, SsfReceiverRegistration> ofIssuer = this.registrations.computeIfAbsent(issuer,
                    (key) -> new LinkedHashMap<>());
            registration.clientId().ifPresent((clientId) -> ofIssuer.values().forEach((other) -> {
                if (!other.name().equals(registration.name()) && clientId.equals(other.clientId().orElse(null))) {
                    throw new IllegalArgumentException(
                            "The client " + clientId + " is the receiver " + other.name() + " already");
                }
            }));
            ofIssuer.put(registration.name(), registration);
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public boolean delete(String issuer, String name) {
        this.lock.lock();
        try {
            Map<String, SsfReceiverRegistration> ofIssuer = this.registrations.get(issuer);
            return ofIssuer != null && ofIssuer.remove(name) != null;
        }
        finally {
            this.lock.unlock();
        }
    }

}
