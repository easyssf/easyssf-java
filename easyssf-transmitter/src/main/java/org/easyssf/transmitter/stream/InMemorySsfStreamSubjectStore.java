package org.easyssf.transmitter.stream;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;

/**
 * Keeps the registrations in memory, as the streams that follow or leave out each
 * subject: they are gone when the process ends, and each instance of the application has
 * its own.
 */
public class InMemorySsfStreamSubjectStore implements SsfStreamSubjectStore {

    /** a lock rather than synchronized, which pins virtual threads before JDK 24 */
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * the streams a subject is registered with and in which way, by issuer and subject
     */
    private final Map<Subject, Map<String, Kind>> registrations = new HashMap<>();

    @Override
    public void register(String issuer, String streamId, Map<String, Object> subject, Kind kind) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.hasText(streamId, "streamId must not be empty");
        SsfAssert.notNull(subject, "subject must not be null");
        SsfAssert.notNull(kind, "kind must not be null");
        this.lock.lock();
        try {
            this.registrations
                .computeIfAbsent(new Subject(issuer, SsfCollections.copyOf(subject)), (key) -> new HashMap<>())
                .put(streamId, kind);
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public boolean unregister(String issuer, String streamId, Map<String, Object> subject) {
        this.lock.lock();
        try {
            Subject key = new Subject(issuer, subject);
            Map<String, Kind> streams = this.registrations.get(key);
            if (streams == null || streams.remove(streamId) == null) {
                return false;
            }
            if (streams.isEmpty()) {
                this.registrations.remove(key);
            }
            return true;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Set<String> findStreams(String issuer, Collection<Map<String, Object>> subjects, Kind kind) {
        this.lock.lock();
        try {
            Set<String> found = new HashSet<>();
            for (Map<String, Object> subject : subjects) {
                this.registrations.getOrDefault(new Subject(issuer, subject), Map.of())
                    .forEach((streamId, registered) -> {
                        if (registered == kind) {
                            found.add(streamId);
                        }
                    });
            }
            return found;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public void clear(String issuer, String streamId) {
        this.lock.lock();
        try {
            this.registrations.entrySet()
                .removeIf((entry) -> entry.getKey().issuer().equals(issuer) && entry.getValue().remove(streamId) != null
                        && entry.getValue().isEmpty());
        }
        finally {
            this.lock.unlock();
        }
    }

    private record Subject(
            String issuer,
            Map<String, Object> subject
    ) {
    }

}
