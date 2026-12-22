package org.easyssf.transmitter.delivery;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import org.easyssf.core.support.SsfAssert;

/**
 * Keeps the SETs in memory: what was not delivered is lost when the process ends, and an
 * event is not tied to the transaction that caused it.
 */
public class InMemorySsfEventQueue implements SsfEventQueue {

    /** a lock rather than synchronized, which pins virtual threads before JDK 24 */
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * The SETs of each stream by {@code jti}, in the order they were added. Not a
     * {@code Deque}: nothing is taken from the head. A SET is read without being removed,
     * and removed by its {@code jti} whenever the receiver acknowledges it, in any order
     * (RFC 8936, section 2.4), which a linked map does without a scan.
     */
    private final Map<Stream, Map<String, String>> queues = new HashMap<>();

    @Override
    public void enqueue(String issuer, String streamId, String jti, String encodedSet) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.hasText(streamId, "streamId must not be empty");
        SsfAssert.hasText(jti, "jti must not be empty");
        SsfAssert.hasText(encodedSet, "encodedSet must not be empty");
        this.lock.lock();
        try {
            this.queues.computeIfAbsent(new Stream(issuer, streamId), (stream) -> new LinkedHashMap<>())
                .put(jti, encodedSet);
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Map<String, String> peek(String issuer, String streamId, int maxEvents) {
        this.lock.lock();
        try {
            Map<String, String> sets = new LinkedHashMap<>();
            for (Map.Entry<String, String> set : this.queues.getOrDefault(new Stream(issuer, streamId), Map.of())
                .entrySet()) {
                if (sets.size() >= maxEvents) {
                    break;
                }
                sets.put(set.getKey(), set.getValue());
            }
            return sets;
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public void acknowledge(String issuer, String streamId, Collection<String> jtis) {
        this.lock.lock();
        try {
            Map<String, String> queue = this.queues.get(new Stream(issuer, streamId));
            if (queue != null) {
                jtis.forEach(queue::remove);
            }
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public int size(String issuer, String streamId) {
        this.lock.lock();
        try {
            return this.queues.getOrDefault(new Stream(issuer, streamId), Map.of()).size();
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public void clear(String issuer, String streamId) {
        this.lock.lock();
        try {
            this.queues.remove(new Stream(issuer, streamId));
        }
        finally {
            this.lock.unlock();
        }
    }

    private record Stream(String issuer, String streamId) {
    }

}
