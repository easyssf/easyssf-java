package org.easyssf.transmitter.lock;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A lock that the instances of an application share, for what only one of them may do at
 * a time:
 * <ul>
 * <li>claiming entries of the outbox, so that two
 * {@link org.easyssf.transmitter.outbox.SsfOutboxDrainer drainers} of the same entries do
 * not claim at the same instant;</li>
 * <li>changing the streams of a transmitter, so that the rules that hold across the
 * streams of a receiver, how many it has and which event types each delivers, are checked
 * against streams nobody else is changing.</li>
 * </ul>
 *
 * <p>
 * Where several nodes work on one database the lock has to be the database's or the
 * cluster's: a row with a lease, an advisory lock, or the scheduler lock an application
 * has already. {@link #local()} is for one process.
 */
public interface SsfTransmitterLock {

    /**
     * Takes the lock if nobody has it.
     * @param name what is locked
     * @param holder who asks; the same holder may take a lock again that it has
     * @param lease after how long the lock is free again whatever became of its holder
     * @return whether the caller has the lock now
     */
    boolean tryAcquire(String name, String holder, Duration lease);

    /**
     * Gives the lock back, if the holder still has it.
     */
    void release(String name, String holder);

    /**
     * @param issuer the issuer of a transmitter
     * @return the name of the lock the streams of that transmitter are changed under
     */
    static String streamsOf(String issuer) {
        return "easyssf-streams:" + issuer;
    }

    /**
     * @return a lock within one process, which is all a transmitter that keeps its state
     * in memory needs
     */
    static SsfTransmitterLock local() {
        return Local.INSTANCE;
    }

    /**
     * The lock of this process: one for all that ask, as they may share a store.
     */
    final class Local implements SsfTransmitterLock {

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
