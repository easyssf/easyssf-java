package org.easyssf.receiver.jdbc;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.receiver.thread.SsfReceiverThreads;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Purges the expired rows of the {@link JdbcSsfExpiringStore stores} periodically, so
 * that they do not linger in a receiver that gets no events for a while. Either call
 * {@link #purgeExpired()} from the scheduler of the application, or {@link #start()} to
 * run it on a daemon thread of its own.
 */
public class JdbcSsfStoreCleanup {

    private static final Logger logger = LoggerFactory.getLogger(JdbcSsfStoreCleanup.class);

    private final List<JdbcSsfExpiringStore> stores;

    private final Duration interval;

    private ScheduledExecutorService executor;

    private volatile ThreadFactory threadFactory = SsfReceiverThreads.DEFAULTS.storeCleanup();

    /**
     * @param stores the stores to purge
     * @param interval how often; the periodic cleanup is off when zero or negative
     */
    public JdbcSsfStoreCleanup(List<JdbcSsfExpiringStore> stores, Duration interval) {
        SsfAssert.notNull(stores, "stores must not be null");
        SsfAssert.notNull(interval, "interval must not be null");
        this.stores = List.copyOf(stores);
        this.interval = interval;
    }

    public boolean isEnabled() {
        return this.interval.isPositive() && !this.stores.isEmpty();
    }

    /**
     * Purges the expired rows of all stores once.
     * @return the number of rows deleted
     */
    public int purgeExpired() {
        int deleted = 0;
        for (JdbcSsfExpiringStore store : this.stores) {
            try {
                deleted += store.purgeExpired();
            }
            catch (RuntimeException ex) {
                logger.warn("Could not purge the expired rows of " + store.getClass().getSimpleName(), ex);
            }
        }
        if (deleted > 0 && logger.isDebugEnabled()) {
            logger.debug("Purged " + deleted + " expired rows");
        }
        return deleted;
    }

    /**
     * Sets what creates the thread the stores are purged on, for a framework that manages
     * its threads; before {@link #start()}. By default a platform daemon thread named
     * {@code easyssf-receiver-jdbc-cleanup}.
     */
    public void setThreadFactory(ThreadFactory threadFactory) {
        if (threadFactory == null) {
            throw new IllegalArgumentException("threadFactory must not be null");
        }
        this.threadFactory = threadFactory;
    }

    /**
     * Starts purging periodically on a daemon thread, if enabled.
     */
    public synchronized void start() {
        if (this.executor != null || !isEnabled()) {
            return;
        }
        this.executor = Executors.newSingleThreadScheduledExecutor(this.threadFactory);
        long millis = this.interval.toMillis();
        this.executor.scheduleWithFixedDelay(this::purgeExpired, millis, millis, TimeUnit.MILLISECONDS);
    }

    public synchronized void stop() {
        if (this.executor != null) {
            this.executor.shutdownNow();
            this.executor = null;
        }
    }

    public synchronized boolean isRunning() {
        return this.executor != null;
    }

}
