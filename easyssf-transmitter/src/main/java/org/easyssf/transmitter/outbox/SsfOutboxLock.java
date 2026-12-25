package org.easyssf.transmitter.outbox;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps two {@link SsfOutboxDrainer drainers} of the same entries from claiming at the
 * same instant. The claim of a store keeps an owner with one tick by what earlier ticks
 * left behind, which says nothing about a tick that claims right now; this lock does.
 *
 * <p>
 * Where several nodes drain one database the lock has to be the database's or the
 * cluster's: a row with a lease, an advisory lock, or the scheduler lock an application
 * has already.
 */
public interface SsfOutboxLock {

    /**
     * Takes the lock if nobody has it.
     * @param name what is locked: the drainer of a kind
     * @param holder who asks, the same for every call of one drainer
     * @param lease after how long the lock is free again whatever became of its holder
     * @return whether the caller has the lock now
     */
    boolean tryAcquire(String name, String holder, Duration lease);

    /**
     * Gives the lock back, if the holder still has it.
     */
    void release(String name, String holder);

    /**
     * @return a lock for the drainers of one process, which is all an outbox in memory
     * needs
     */
    static SsfOutboxLock local() {
        return Local.INSTANCE;
    }

    /**
     * The lock of this process: one for all drainers, as they may share a store.
     */
    final class Local implements SsfOutboxLock {

        private static final Local INSTANCE = new Local();

        private final Map<String, String> holders = new ConcurrentHashMap<>();

        private Local() {
        }

        @Override
        public boolean tryAcquire(String name, String holder, Duration lease) {
            return holder.equals(this.holders.computeIfAbsent(name, (key) -> holder));
        }

        @Override
        public void release(String name, String holder) {
            this.holders.remove(name, holder);
        }

    }

}
