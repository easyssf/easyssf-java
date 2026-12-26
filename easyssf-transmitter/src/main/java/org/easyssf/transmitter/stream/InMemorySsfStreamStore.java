package org.easyssf.transmitter.stream;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import org.easyssf.core.support.SsfAssert;

/**
 * Keeps the streams in memory: they are gone when the process ends, and each instance of
 * the application has its own.
 */
public class InMemorySsfStreamStore implements SsfStreamStore {

    /** a lock rather than synchronized, which pins virtual threads before JDK 24 */
    private final ReentrantLock lock = new ReentrantLock();

    /** the streams of each issuer by their identifier, in the order they were created */
    private final Map<String, Map<String, SsfEventStream>> streams = new HashMap<>();

    @Override
    public Optional<SsfEventStream> find(String issuer, String streamId) {
        this.lock.lock();
        try {
            return Optional.ofNullable(this.streams.getOrDefault(issuer, Map.of()).get(streamId));
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public List<SsfEventStream> findByReceiver(String issuer, String receiver) {
        return findAll(issuer).stream().filter((stream) -> stream.receiver().equals(receiver)).toList();
    }

    @Override
    public List<SsfEventStream> findAll(String issuer) {
        this.lock.lock();
        try {
            return List.copyOf(this.streams.getOrDefault(issuer, Map.of()).values());
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public void save(SsfEventStream stream) {
        SsfAssert.notNull(stream, "stream must not be null");
        SsfAssert.hasText(stream.issuer(), "the stream must have an issuer");
        this.lock.lock();
        try {
            Map<String, SsfEventStream> ofIssuer = this.streams.computeIfAbsent(stream.issuer(),
                    (issuer) -> new LinkedHashMap<>());
            // when the receiver was seen is noted apart from what else changes a stream:
            // a stream that was read before does not take it back
            SsfEventStream stored = ofIssuer.get(stream.streamId());
            boolean seenLater = stored != null
                    && stored.metadata().lastActivityAt().isAfter(stream.metadata().lastActivityAt());
            ofIssuer.put(stream.streamId(),
                    seenLater ? stream.toBuilder()
                        .metadata(stream.metadata().withLastActivityAt(stored.metadata().lastActivityAt()))
                        .build() : stream);
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public boolean delete(String issuer, String streamId) {
        this.lock.lock();
        try {
            Map<String, SsfEventStream> streams = this.streams.get(issuer);
            return streams != null && streams.remove(streamId) != null;
        }
        finally {
            this.lock.unlock();
        }
    }

}
