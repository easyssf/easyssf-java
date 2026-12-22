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
    private final Map<String, Map<String, String>> queues = new HashMap<>();

    @Override
    public void enqueue(String streamId, String jti, String encodedSet) {
        SsfAssert.hasText(streamId, "streamId must not be empty");
        SsfAssert.hasText(jti, "jti must not be empty");
        SsfAssert.hasText(encodedSet, "encodedSet must not be empty");
        this.lock.lock();
        try {
            this.queues.computeIfAbsent(streamId, (id) -> new LinkedHashMap<>()).put(jti, encodedSet);
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public Map<String, String> peek(String streamId, int maxEvents) {
        this.lock.lock();
        try {
            Map<String, String> sets = new LinkedHashMap<>();
            for (Map.Entry<String, String> set : this.queues.getOrDefault(streamId, Map.of()).entrySet()) {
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
    public void acknowledge(String streamId, Collection<String> jtis) {
        this.lock.lock();
        try {
            Map<String, String> queue = this.queues.get(streamId);
            if (queue != null) {
                jtis.forEach(queue::remove);
            }
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public int size(String streamId) {
        this.lock.lock();
        try {
            return this.queues.getOrDefault(streamId, Map.of()).size();
        }
        finally {
            this.lock.unlock();
        }
    }

    @Override
    public void clear(String streamId) {
        this.lock.lock();
        try {
            this.queues.remove(streamId);
        }
        finally {
            this.lock.unlock();
        }
    }

}
