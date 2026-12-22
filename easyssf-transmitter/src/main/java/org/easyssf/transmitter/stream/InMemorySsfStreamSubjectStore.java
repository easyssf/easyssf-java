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
 * Keeps the registrations in memory, as the streams that follow each subject: they are
 * gone when the process ends, and each instance of the application has its own.
 */
public class InMemorySsfStreamSubjectStore implements SsfStreamSubjectStore {

    /** a lock rather than synchronized, which pins virtual threads before JDK 24 */
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * the identifiers of the streams a subject is registered with, by issuer and subject
     */
    private final Map<Subject, Set<String>> streams = new HashMap<>();

    @Override
    public void add(String issuer, String streamId, Map<String, Object> subject) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.hasText(streamId, "streamId must not be empty");
        SsfAssert.notNull(subject, "subject must not be null");
        this.lock.lock();
        try {
            this.streams.computeIfAbsent(new Subject(issuer, SsfCollections.copyOf(subject)), (key) -> new HashSet<>())
                .add(streamId);
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public boolean remove(String issuer, String streamId, Map<String, Object> subject) {
        this.lock.lock();
        try {
            Subject key = new Subject(issuer, subject);
            Set<String> streams = this.streams.get(key);
            if (streams == null || !streams.remove(streamId)) {
                return false;
            }
            if (streams.isEmpty()) {
                this.streams.remove(key);
            }
            return true;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Set<String> findStreams(String issuer, Collection<Map<String, Object>> subjects) {
        this.lock.lock();
        try {
            Set<String> found = new HashSet<>();
            for (Map<String, Object> subject : subjects) {
                found.addAll(this.streams.getOrDefault(new Subject(issuer, subject), Set.of()));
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
            this.streams.entrySet()
                .removeIf((entry) -> entry.getKey().issuer().equals(issuer) && entry.getValue().remove(streamId)
                        && entry.getValue().isEmpty());
        }
        finally {
            this.lock.unlock();
        }
    }

    private record Subject(String issuer, Map<String, Object> subject) {
    }

}
