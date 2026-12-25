package org.easyssf.transmitter.delivery.push;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.locks.ReentrantLock;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.delivery.SsfEventQueue;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pushes what waits in the {@link SsfEventQueue queue} of a stream to its receiver (RFC
 * 8935), one SET per request and in the order they were queued.
 *
 * <p>
 * A SET leaves the queue when the receiver accepted it, and when the receiver refused it,
 * as it would refuse it again. When the receiver cannot be reached the SET stays and
 * {@link #drain(String, String) draining} stops; it is tried again the next time
 * something happens on the stream. There is no timer and no backoff: that is the business
 * of a transactional outbox.
 */
public class SsfPushDelivery implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(SsfPushDelivery.class);

    private final SsfStreamStore streamStore;

    private final SsfEventQueue eventQueue;

    private final SsfSetPusher pusher;

    private final Executor executor;

    /** whether the executor was created here and is shut down with this */
    private final boolean ownsExecutor;

    /**
     * one drain per stream at a time keeps the order; locks rather than synchronized,
     * which pins virtual threads before JDK 24
     */
    private final Map<Stream, ReentrantLock> draining = new ConcurrentHashMap<>();

    /**
     * Pushes on virtual threads of its own, one per task, which {@link #close()} ends.
     */
    public SsfPushDelivery(SsfStreamStore streamStore, SsfEventQueue eventQueue, SsfSetPusher pusher) {
        this(streamStore, eventQueue, pusher, Executors.newVirtualThreadPerTaskExecutor(), true);
    }

    /**
     * @param executor the executor SETs are pushed on; it is the caller's and not closed
     * with this
     */
    public SsfPushDelivery(SsfStreamStore streamStore, SsfEventQueue eventQueue, SsfSetPusher pusher,
            Executor executor) {
        this(streamStore, eventQueue, pusher, executor, false);
    }

    private SsfPushDelivery(SsfStreamStore streamStore, SsfEventQueue eventQueue, SsfSetPusher pusher,
            Executor executor, boolean ownsExecutor) {
        SsfAssert.notNull(streamStore, "streamStore must not be null");
        SsfAssert.notNull(eventQueue, "eventQueue must not be null");
        SsfAssert.notNull(pusher, "pusher must not be null");
        SsfAssert.notNull(executor, "executor must not be null");
        this.streamStore = streamStore;
        this.eventQueue = eventQueue;
        this.pusher = pusher;
        this.executor = executor;
        this.ownsExecutor = ownsExecutor;
    }

    /**
     * Stops pushing: the executor is shut down if it is this delivery's own. What waits
     * for delivery stays in the queue.
     */
    @Override
    public void close() {
        if (this.ownsExecutor && this.executor instanceof ExecutorService own) {
            own.shutdown();
        }
    }

    /**
     * Pushes what waits for the stream, on the executor. Does nothing for a stream that
     * is polled, paused, disabled or gone.
     */
    public void drain(String issuer, String streamId) {
        try {
            this.executor.execute(() -> drainNow(issuer, streamId));
        }
        catch (RejectedExecutionException ex) {
            logger.debug("Not pushing to stream " + streamId + ": the transmitter is closing");
        }
    }

    /**
     * Forgets a stream that was deleted.
     */
    public void forget(String issuer, String streamId) {
        this.draining.remove(new Stream(issuer, streamId));
    }

    void drainNow(String issuer, String streamId) {
        ReentrantLock lock = this.draining.computeIfAbsent(new Stream(issuer, streamId),
                (stream) -> new ReentrantLock());
        lock.lock();
        try {
            while (pushNext(issuer, streamId)) {
                // until the queue is empty or the receiver cannot be reached
            }
        }
        catch (RuntimeException ex) {
            logger.warn("Pushing to stream " + streamId + " failed", ex);
        }
        finally {
            lock.unlock();
        }
    }

    /**
     * @return whether there may be more to push
     */
    private boolean pushNext(String issuer, String streamId) {
        // read anew for every SET: the stream may have been paused or changed meanwhile
        SsfEventStream stream = this.streamStore.find(issuer, streamId).orElse(null);
        if (stream == null || !stream.isPush() || !stream.isEnabled()) {
            return false;
        }
        URI endpoint = stream.configuration().deliveryEndpointUrl();
        Map<String, String> next = this.eventQueue.peek(issuer, streamId, 1);
        if (endpoint == null || next.isEmpty()) {
            return false;
        }
        Map.Entry<String, String> set = next.entrySet().iterator().next();
        SsfSetPusher.Result result = this.pusher.push(endpoint, stream.pushAuthorizationHeader(), set.getValue());
        switch (result.outcome()) {
            case ACCEPTED -> {
                this.eventQueue.acknowledge(issuer, streamId, List.of(set.getKey()));
                logger.debug("Pushed SET " + set.getKey() + " to stream " + streamId);
                return true;
            }
            case REFUSED -> {
                this.eventQueue.acknowledge(issuer, streamId, List.of(set.getKey()));
                logger.warn("The receiver of stream " + streamId + " refused SET " + set.getKey() + " with "
                        + result.error() + ((result.description() != null) ? ": " + result.description() : "")
                        + "; it is not sent again");
                return true;
            }
            default -> {
                logger.warn("Could not push SET " + set.getKey() + " to stream " + streamId + " (" + result.error()
                        + "); it stays queued");
                return false;
            }
        }
    }

    private record Stream(String issuer, String streamId) {
    }

}
