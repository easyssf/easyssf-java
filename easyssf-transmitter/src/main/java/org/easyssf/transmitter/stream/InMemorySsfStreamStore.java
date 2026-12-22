package org.easyssf.transmitter.stream;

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

    private final Map<String, SsfEventStream> streams = new LinkedHashMap<>();

    @Override
    public Optional<SsfEventStream> find(String streamId) {
        this.lock.lock();
        try {
            return Optional.ofNullable(this.streams.get(streamId));
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public List<SsfEventStream> findByReceiver(String receiver) {
        return findAll().stream().filter((stream) -> stream.receiver().equals(receiver)).toList();
    }

    @Override
    public List<SsfEventStream> findAll() {
        this.lock.lock();
        try {
            return List.copyOf(this.streams.values());
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public void save(SsfEventStream stream) {
        SsfAssert.notNull(stream, "stream must not be null");
        this.lock.lock();
        try {
            this.streams.put(stream.streamId(), stream);
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public boolean delete(String streamId) {
        this.lock.lock();
        try {
            return this.streams.remove(streamId) != null;
        }
        finally {
            this.lock.unlock();
        }
    }

}
