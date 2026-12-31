package org.easyssf.receiver.poll;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUnicode;
import org.easyssf.core.support.SsfUris;
import org.easyssf.receiver.event.SsfEventHandlingException;
import org.easyssf.receiver.event.SsfSetInProgressException;
import org.easyssf.receiver.metrics.SsfReceiverMetrics;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetClaims;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.receiver.thread.SsfReceiverThreads;
import org.easyssf.receiver.transmitter.SsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;
import org.easyssf.receiver.transmitter.SsfTransmitterUriPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * Fetches SETs from the poll endpoint of the transmitter (RFC 8936).
 *
 * <p>
 * A SET is acknowledged once it was handled. An invalid SET is reported as an error to
 * the transmitter. A SET that could not be handled is neither acknowledged nor reported,
 * the transmitter delivers it again with a later poll. Acknowledgements and error reports
 * ride on the next poll request (section 2.4) and wait in the {@link SsfPollAckStore}
 * until that request succeeded; with the in-memory store of the default they are lost
 * when the application stops, with a durable store they survive a restart.
 *
 * <p>
 * By default the poller polls at a fixed {@link #setInterval(Duration) interval} and asks
 * the transmitter to answer right away ({@code returnImmediately: true}, short polling).
 * With {@link #setLongPolling(Duration) long polling} it keeps one request outstanding
 * instead: the transmitter holds the request until SETs are available or its hold time
 * elapses (section 2.5), and the poller sends the next request as soon as it has handled
 * the response. A backlog is fetched with immediate requests in both modes.
 *
 * <p>
 * Until the poll endpoint of the stream is known, typically because the
 * {@code SsfStreamRegistrar} is still registering the stream when the poller starts, the
 * poller looks again every {@link #setEndpointRetry(Duration) endpoint retry} (one
 * second) rather than waiting the interval: not knowing the endpoint is a condition of
 * the startup, not a request of the transmitter to slow down. {@link #wakeUp()} ends the
 * pause between two polls altogether; {@code SsfTransmitter} calls it when the stream is
 * registered, so that the first poll follows the registration at once.
 *
 * <p>
 * The poll request carries the access token, so the poll endpoint is held to the
 * {@link #setUriPolicy(SsfTransmitterUriPolicy) URI policy} of the transmitter's metadata
 * endpoints before the first request goes out: {@code https}, or {@code http} on loopback
 * addresses only, whether the endpoint was configured or taken from the stream
 * configuration the transmitter returned.
 */
public class SsfPoller {

    private static final Logger logger = LoggerFactory.getLogger(SsfPoller.class);

    private static final Duration DEFAULT_MAX_PAUSE = Duration.ofMinutes(5);

    private static final int MAX_REQUESTS_PER_POLL = 100;

    /**
     * How much longer than the hold time of the transmitter a long poll waits for the
     * response.
     */
    private static final Duration LONG_POLL_MARGIN = Duration.ofSeconds(10);

    /**
     * A long poll that comes back empty faster than this was not held: the transmitter
     * does not support long polling, and the poller waits the interval before the next
     * request instead of asking again at once.
     */
    private static final Duration MIN_HOLD = Duration.ofSeconds(1);

    /**
     * How long {@link #stop()} goes on sending pending acknowledgements, batch after
     * batch. Every request is given the time that is left as its timeout
     * ({@link SsfHttpRequest#timeout()}), which the {@code JdkSsfHttpClient} holds the
     * whole response to, head and body; an HTTP client that does not take a timeout per
     * request waits for the response as long as it is configured to, and the request for
     * a new access token, if one is needed, is not bounded by it either.
     */
    private static final Duration FLUSH_TIME = Duration.ofSeconds(5);

    /**
     * How many acknowledgements and error reports the poller keeps itself, for SETs whose
     * {@code jti} a store does not keep, see {@link #record}. A transmitter that sends
     * such identifiers is broken or hostile, so what is kept is bounded, for all the
     * transmitters or endpoints the poller has polled together.
     */
    private static final int MAX_UNSTORED_ACKS = 100;

    /**
     * The longest {@code jti} that is sent back to the transmitter. A SET with a longer
     * one is not reported.
     */
    private static final int MAX_REPORTED_JTI_LENGTH = 8192;

    private final SsfHttpClient httpClient;

    private final SsfTransmitterTokenProvider tokenProvider;

    private final Supplier<URI> endpoint;

    private final SsfSetProcessor processor;

    private SsfPollAckStore ackStore = new InMemorySsfPollAckStore();

    private int maxAckBatch = 1000;

    private SsfReceiverMetrics metrics = SsfReceiverMetrics.NOOP;

    private Duration interval = Duration.ofSeconds(30);

    private Duration initialDelay = Duration.ZERO;

    private Duration endpointRetry = Duration.ofSeconds(1);

    private Duration longPollingHold;

    private boolean flushOnStop = true;

    private boolean allowEmptyResponse;

    private final AtomicBoolean emptyResponseSeen = new AtomicBoolean();

    private ThreadFactory threadFactory = SsfReceiverThreads.DEFAULTS.poller();

    private int maxEvents = 100;

    private String transmitter;

    private Duration rateLimitFallback;

    private Duration maxPause = DEFAULT_MAX_PAUSE;

    private volatile Instant pausedUntil = Instant.MIN;

    private volatile Instant lastPollAt;

    private volatile Instant lastSuccessfulPollAt;

    private volatile String lastPollError;

    /**
     * The thread of the current run; a thread that finds another one here, or none, has
     * been stopped and ends, even if {@link #start()} was called again meanwhile
     */
    private volatile Thread thread;

    private SsfTransmitterUriPolicy uriPolicy = SsfTransmitterUriPolicy.DEFAULT;

    /** the endpoint the policy last accepted, so that it is checked once, not per poll */
    private volatile URI checkedEndpoint;

    private final ReentrantLock polling = new ReentrantLock();

    /** start() and stop() are idempotent and safe to call from any thread */
    private final ReentrantLock lifecycle = new ReentrantLock();

    private final ReentrantLock pausing = new ReentrantLock();

    /**
     * What waits for a transmitter and is not in the store, oldest first, see
     * {@link #record}. Guarded by {@link #unstored}.
     */
    private final Map<UnstoredAck, SsfPendingAck> unstoredAcks = new LinkedHashMap<>();

    private final ReentrantLock unstored = new ReentrantLock();

    /**
     * What {@link SsfReceiverMetrics#pollerStarted} gets to read the pending
     * acknowledgements: a field, not a fresh method reference per start, as Micrometer
     * refers to the state of a gauge weakly and reports {@code NaN} once it is collected.
     * The gauge lives as long as the poller.
     */
    private final IntSupplier pendingAckCount = this::getPendingAckCount;

    private final Condition wokenUp = this.pausing.newCondition();

    /** only read and written while holding {@code pausing}, hence not volatile */
    private boolean wakeUpRequested;

    /**
     * @param httpClient used to call the transmitter
     * @param tokenProvider provides the access token to authenticate with
     * @param endpoint supplies the poll endpoint, {@code null} as long as it is not known
     * @param processor processes the fetched SETs
     */
    public SsfPoller(SsfHttpClient httpClient, SsfTransmitterTokenProvider tokenProvider, Supplier<URI> endpoint,
            SsfSetProcessor processor) {
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        SsfAssert.notNull(tokenProvider, "tokenProvider must not be null");
        SsfAssert.notNull(endpoint, "endpoint must not be null");
        SsfAssert.notNull(processor, "processor must not be null");
        this.httpClient = httpClient;
        this.tokenProvider = tokenProvider;
        this.endpoint = endpoint;
        this.processor = processor;
    }

    public void setMetrics(SsfReceiverMetrics metrics) {
        SsfAssert.notNull(metrics, "metrics must not be null");
        this.metrics = metrics;
    }

    /**
     * @param ackStore keeps the acknowledgements until a poll request carried them; an
     * {@link InMemorySsfPollAckStore} by default
     */
    public void setAckStore(SsfPollAckStore ackStore) {
        SsfAssert.notNull(ackStore, "ackStore must not be null");
        this.ackStore = ackStore;
    }

    /**
     * @param maxAckBatch the most acknowledgements and error reports one request carries,
     * the rest goes with the next one; 1000 by default
     */
    public void setMaxAckBatch(int maxAckBatch) {
        SsfAssert.isTrue(maxAckBatch > 0, "maxAckBatch must be positive");
        this.maxAckBatch = maxAckBatch;
    }

    /**
     * Sets the time between two polls. With long polling, the pause after a failed
     * request or after a transmitter answered an empty long poll at once.
     */
    public void setInterval(Duration interval) {
        SsfAssert.isTrue(interval != null && interval.isPositive(), "interval must be positive");
        this.interval = interval;
    }

    public void setInitialDelay(Duration initialDelay) {
        SsfAssert.isTrue(initialDelay != null && !initialDelay.isNegative(), "initialDelay must not be negative");
        this.initialDelay = initialDelay;
    }

    /**
     * How soon the poller looks again while the poll endpoint of the stream is not known
     * yet, one second by default; never longer than the interval.
     */
    public void setEndpointRetry(Duration endpointRetry) {
        SsfAssert.isTrue(endpointRetry != null && endpointRetry.isPositive(), "endpointRetry must be positive");
        this.endpointRetry = endpointRetry;
    }

    /**
     * Switches to long polling (RFC 8936, section 2.5): the first request of a poll asks
     * the transmitter to hold it until SETs are available
     * ({@code returnImmediately: false}), and a running poller sends the next request as
     * soon as a response was handled.
     * @param hold how long the transmitter holds a request, part of the agreement with it
     * (section 2.2); the request waits that long plus a margin for the response.
     * {@code null} returns to short polling.
     */
    public void setLongPolling(Duration hold) {
        SsfAssert.isTrue(hold == null || hold.isPositive(), "hold must be positive");
        this.longPollingHold = hold;
    }

    public boolean isLongPolling() {
        return this.longPollingHold != null;
    }

    /**
     * A poll response is a JSON object with a {@code sets} member, which is an empty JSON
     * object if there are no SETs (RFC 8936, section 2.3); any other answer fails the
     * poll. For a transmitter that answers a poll without SETs with an empty body or with
     * a JSON object without {@code sets}, against the RFC, such an answer can be taken
     * for a response without SETs. A {@code sets} member that is not a JSON object fails
     * the poll all the same.
     * @param allowEmptyResponse whether an empty body and a JSON object without
     * {@code sets} count as a response without SETs; {@code false} by default
     */
    public void setAllowEmptyResponse(boolean allowEmptyResponse) {
        this.allowEmptyResponse = allowEmptyResponse;
    }

    /**
     * @param flushOnStop whether {@link #stop()} sends the pending acknowledgements with
     * last requests, so that the transmitter does not deliver the SETs again after a
     * restart; {@code true} by default
     */
    public void setFlushOnStop(boolean flushOnStop) {
        this.flushOnStop = flushOnStop;
    }

    /**
     * Sets what creates the thread {@link #start()} polls on, for a framework that
     * manages its threads, names them per transmitter or prefers virtual threads
     * ({@code Thread.ofVirtual().name("easyssf-receiver-poller").factory()} works: the
     * loop only blocks in the HTTP call and in sleeps). By default a platform daemon
     * thread named {@code easyssf-receiver-poller}. {@link #stop()} interrupts the
     * thread, so the factory must not hand out threads that swallow interrupts.
     */
    public void setThreadFactory(ThreadFactory threadFactory) {
        SsfAssert.notNull(threadFactory, "threadFactory must not be null");
        this.threadFactory = threadFactory;
    }

    /**
     * What the poll endpoint must look like before the access token is sent to it, the
     * {@link SsfTransmitterUriPolicy#DEFAULT default} unless set: {@code https}, or
     * {@code http} on loopback addresses only. Pass
     * {@link SsfTransmitterUriPolicy#INSECURE} for a transmitter without TLS in a test
     * setup.
     */
    public void setUriPolicy(SsfTransmitterUriPolicy uriPolicy) {
        SsfAssert.notNull(uriPolicy, "uriPolicy must not be null");
        this.uriPolicy = uriPolicy;
        this.checkedEndpoint = null;
    }

    /**
     * @param transmitter the issuer of the transmitter that is polled, for the metrics
     * and as the key of its acknowledgements in the {@link SsfPollAckStore}
     */
    public void setTransmitter(String transmitter) {
        this.transmitter = transmitter;
    }

    /**
     * @param rateLimitFallback how long to pause polling after a {@code 429 Too Many
     * Requests} without a {@code Retry-After} header; {@code null}, the default, to poll
     * again at the regular interval
     */
    public void setRateLimitFallback(Duration rateLimitFallback) {
        SsfAssert.isTrue(rateLimitFallback == null || !rateLimitFallback.isNegative(),
                "rateLimitFallback must not be negative");
        this.rateLimitFallback = rateLimitFallback;
    }

    /**
     * @param maxPause the longest pause a {@code Retry-After} header or the rate limit
     * fallback can cause, 5 minutes by default
     */
    public void setMaxPause(Duration maxPause) {
        SsfAssert.isTrue(maxPause != null && maxPause.isPositive(), "maxPause must be positive");
        this.maxPause = maxPause;
    }

    /**
     * Sets the maximum number of SETs fetched with one request.
     */
    public void setMaxEvents(int maxEvents) {
        SsfAssert.isTrue(maxEvents > 0, "maxEvents must be positive");
        this.maxEvents = maxEvents;
    }

    /**
     * Starts polling the transmitter on a thread of its own (see
     * {@link #setThreadFactory(ThreadFactory)}): periodically, or with one request always
     * outstanding when long polling. Without it, SETs are only fetched by calling
     * {@link #pollNow()}. Calling it again while running has no effect.
     */
    public void start() {
        this.lifecycle.lock();
        try {
            if (this.thread != null) {
                return;
            }
            this.metrics.pollerStarted(this.transmitter, this.pendingAckCount);
            Thread thread = this.threadFactory.newThread(this::run);
            SsfAssert.notNull(thread, "the thread factory returned no thread");
            this.thread = thread;
            thread.start();
        }
        finally {
            this.lifecycle.unlock();
        }
    }

    /**
     * Stops polling: ends the polling thread, interrupting an outstanding long poll, and
     * sends the pending acknowledgements, in as many requests as their number takes and
     * for a few seconds at most, unless {@link #setFlushOnStop(boolean)} says otherwise.
     */
    public void stop() {
        this.lifecycle.lock();
        try {
            Thread thread = this.thread;
            this.thread = null;
            if (thread != null) {
                thread.interrupt();
                try {
                    if (!thread.join(Duration.ofSeconds(5))) {
                        // a handler is still running; the thread ends once it returns,
                        // as it is no longer the thread of this poller
                        logger.warn("The polling thread is still handling a SET; it ends after the handlers return");
                    }
                }
                catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                if (this.flushOnStop) {
                    flushAcks();
                }
            }
        }
        finally {
            this.lifecycle.unlock();
        }
    }

    public boolean isRunning() {
        return this.thread != null;
    }

    /**
     * Ends the pause between two polls, so that the next poll runs now, on the poller's
     * thread and with its error handling. Does nothing while the poller is not running;
     * {@link #pollNow()} polls on the caller's thread regardless.
     */
    public void wakeUp() {
        this.pausing.lock();
        try {
            if (this.thread != null) {
                this.wakeUpRequested = true;
                this.wokenUp.signalAll();
            }
        }
        finally {
            this.pausing.unlock();
        }
    }

    /**
     * @return when the transmitter was last polled, {@code null} if it was not polled yet
     */
    public Instant getLastPollAt() {
        return this.lastPollAt;
    }

    /**
     * @return when the transmitter was last polled successfully, {@code null} if never
     */
    public Instant getLastSuccessfulPollAt() {
        return this.lastSuccessfulPollAt;
    }

    /**
     * @return why the last poll failed or, if it succeeded, why a SET it fetched could
     * not be processed for a reason nobody expected, a failing store for instance;
     * {@code null} if neither or no poll was made yet
     */
    public String getLastPollError() {
        return this.lastPollError;
    }

    /**
     * @return until when the transmitter asked not to be polled, in the past if it did
     * not
     */
    public Instant getPausedUntil() {
        return this.pausedUntil;
    }

    /**
     * @return the number of acknowledgements and error reports waiting for the next poll
     * request
     */
    public int getPendingAckCount() {
        String key = ackKey(this.endpoint.get());
        return (key != null) ? pendingAckCount(key) : 0;
    }

    private int pendingAckCount(String key) {
        return this.ackStore.size(key) + unstoredAckCount(key);
    }

    private int unstoredAckCount(String key) {
        this.unstored.lock();
        try {
            return (int) this.unstoredAcks.keySet().stream().filter((waiting) -> waiting.key().equals(key)).count();
        }
        finally {
            this.unstored.unlock();
        }
    }

    /**
     * Keeps an acknowledgement or error report for the next poll request. One whose
     * {@code jti} a database may not keep is not given to the store, see
     * {@link #storable}: a SET that is neither acknowledged nor reported is delivered
     * again for good. The poller keeps it itself until a request carried it, under the
     * key the store would keep it under, so that it reaches the transmitter the SET came
     * from and no other one, should the endpoint change. A restart loses it: the
     * transmitter delivers the SET once more, and it is reported then. As a rule these
     * are error reports, the verifier rejects such a SET; the key of a SET in the
     * response, under which a SET with another {@code jti} is reported, is whatever the
     * transmitter sent.
     *
     * <p>
     * The description of an error is text for a person and may quote what the transmitter
     * sent, the {@code jti} of a SET listed under another one for instance: what a
     * database does not keep is replaced in it, see {@link SsfUnicode#storable}, so that
     * the report can be stored.
     * @return whether it was kept; not if the {@code jti} is longer than
     * {@link #MAX_REPORTED_JTI_LENGTH} or {@link #MAX_UNSTORED_ACKS} are waiting already
     * for this key. The SET is not settled then, as the transmitter is not told and
     * delivers it again
     */
    private boolean record(String key, SsfPendingAck reported) {
        String jti = reported.jti();
        String description = SsfUnicode.storable(reported.errorDescription());
        SsfPendingAck ack = Objects.equals(description, reported.errorDescription()) ? reported
                : SsfPendingAck.error(jti, reported.errorCode(), description);
        if (storable(jti)) {
            this.ackStore.record(key, ack);
            return true;
        }
        if (jti.length() > MAX_REPORTED_JTI_LENGTH) {
            logger.warn("Not reporting polled SET " + abbreviate(jti) + " to the transmitter, which will deliver it "
                    + "again: its jti has " + jti.length() + " characters, more than " + MAX_REPORTED_JTI_LENGTH);
            return false;
        }
        UnstoredAck unstored = new UnstoredAck(key, jti);
        this.unstored.lock();
        try {
            if (!this.unstoredAcks.containsKey(unstored) && this.unstoredAcks.size() >= MAX_UNSTORED_ACKS) {
                // the bound holds for all keys together. What waits for another key makes
                // room, the oldest first: with an endpoint that changes it may wait for a
                // transmitter that is not polled any more
                UnstoredAck other = this.unstoredAcks.keySet()
                    .stream()
                    .filter((waiting) -> !waiting.key().equals(key))
                    .findFirst()
                    .orElse(null);
                if (other == null) {
                    logger.warn("Not reporting polled SET " + abbreviate(jti) + " to the transmitter, which will "
                            + "deliver it again: " + MAX_UNSTORED_ACKS + " SETs with a jti the store does not keep "
                            + "wait to be reported");
                    return false;
                }
                this.unstoredAcks.remove(other);
                logger.warn("Not reporting polled SET " + abbreviate(other.jti())
                        + " to the transmitter it came from, which will deliver it again: " + MAX_UNSTORED_ACKS
                        + " SETs with a jti the store does not keep wait to be reported, and another transmitter "
                        + "is the one polled now");
            }
            this.unstoredAcks.put(unstored, ack);
            return true;
        }
        finally {
            this.unstored.unlock();
        }
    }

    /**
     * Whether an acknowledgement store can be expected to keep a {@code jti}: not one
     * longer than {@link NimbusSsfSetVerifier#MAX_JTI_LENGTH}, the length of the column
     * of the JDBC store, not one that is not Unicode, a surrogate without its pair (RFC
     * 8259, section 8.2), which a database refuses or replaces, and not one with U+0000,
     * which is Unicode but which PostgreSQL does not take in a text column. Oracle
     * Database takes an empty string for NULL, which the JTI column does not allow.
     */
    private static boolean storable(String jti) {
        return !jti.isEmpty() && jti.length() <= NimbusSsfSetVerifier.MAX_JTI_LENGTH && SsfUnicode.isWellFormed(jti)
                && jti.indexOf('\0') < 0;
    }

    /**
     * @return what the poller keeps itself for a key, oldest first
     */
    private List<SsfPendingAck> unstoredAcks(String key, int limit) {
        this.unstored.lock();
        try {
            return this.unstoredAcks.entrySet()
                .stream()
                .filter((waiting) -> waiting.getKey().key().equals(key))
                .map(Map.Entry::getValue)
                .limit(limit)
                .toList();
        }
        finally {
            this.unstored.unlock();
        }
    }

    /**
     * Forgets what a request carried, unless it was recorded anew meanwhile.
     */
    private void removeUnstoredAcks(String key, List<SsfPendingAck> sent) {
        this.unstored.lock();
        try {
            sent.forEach((ack) -> this.unstoredAcks.remove(new UnstoredAck(key, ack.jti()), ack));
        }
        finally {
            this.unstored.unlock();
        }
    }

    /**
     * What an acknowledgement the poller keeps itself is found by.
     *
     * @param key the key the store would keep it under, the transmitter or the endpoint
     * @param jti the {@code jti} of the SET
     */
    private record UnstoredAck(
            String key,
            String jti
    ) {
    }

    /**
     * A {@code jti} for a log message or an error description: the transmitter decides
     * how long it is.
     */
    private static String abbreviate(String jti) {
        return (jti.length() <= NimbusSsfSetVerifier.MAX_JTI_LENGTH) ? jti
                : jti.substring(0, 64) + "... (" + jti.length() + " characters)";
    }

    /**
     * @return whether the calling thread is the thread of the current run
     */
    private boolean isCurrentThread() {
        return this.thread == Thread.currentThread();
    }

    private void run() {
        try {
            Thread.sleep(this.initialDelay);
            while (isCurrentThread()) {
                clearWakeUp();
                Duration pause = this.interval;
                long started = System.nanoTime();
                try {
                    PollResult result = this.polling.tryLock() ? pollLocked() : PollResult.SKIPPED;
                    if (result.endpointUnknown()) {
                        // the stream is still being registered: look again soon
                        pause = (this.endpointRetry.compareTo(this.interval) < 0) ? this.endpointRetry : this.interval;
                    }
                    else if (result.skipped()) {
                        pause = pauseWhileSkipped();
                    }
                    else if (isLongPolling()) {
                        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
                        // a SET that was neither acknowledged nor reported, as a handler
                        // failed on it, is returned at once by the next request: without
                        // a pause the transmitter and the handler would be called back to
                        // back until the handler recovers
                        boolean held = result.settled() > 0 || elapsed.compareTo(MIN_HOLD) >= 0;
                        pause = held ? Duration.ZERO : this.interval;
                    }
                }
                catch (RuntimeException ex) {
                    if (!isCurrentThread()) {
                        return;
                    }
                    logger.warn("Could not poll the SSF transmitter: " + said(ex));
                }
                if (isCurrentThread() && pause.isPositive()) {
                    pause(pause);
                }
            }
        }
        catch (InterruptedException ex) {
            // stop() ends the thread
        }
    }

    /**
     * Waits the pause, unless {@link #wakeUp()} ends it earlier.
     */
    private void pause(Duration pause) throws InterruptedException {
        long nanos = pause.toNanos();
        this.pausing.lock();
        try {
            while (!this.wakeUpRequested && nanos > 0 && isCurrentThread()) {
                nanos = this.wokenUp.awaitNanos(nanos);
            }
        }
        finally {
            this.pausing.unlock();
        }
    }

    /**
     * A wake-up during a poll is not kept: a registration that completes meanwhile is
     * picked up by the endpoint retry.
     */
    private void clearWakeUp() {
        this.pausing.lock();
        try {
            this.wakeUpRequested = false;
        }
        finally {
            this.pausing.unlock();
        }
    }

    private PollResult pollLocked() {
        try {
            return poll();
        }
        finally {
            this.polling.unlock();
        }
    }

    private Duration pauseWhileSkipped() {
        Instant pausedUntil = this.pausedUntil;
        Duration untilResume = Duration.between(Instant.now(), pausedUntil);
        return (untilResume.isPositive() && untilResume.compareTo(this.interval) > 0) ? untilResume : this.interval;
    }

    /**
     * Fetches and processes the SETs that are available at the transmitter and
     * acknowledges them, with the request answered immediately whether or not long
     * polling is on. One poll runs at a time: a call while another is in progress returns
     * right away.
     * @return the number of SETs fetched, {@code 0} as well if the poll endpoint is not
     * known yet, the transmitter asked to slow down or a poll is in progress
     */
    public int pollNow() {
        if (!this.polling.tryLock()) {
            logger.debug("Not polling, a poll is in progress");
            return 0;
        }
        try {
            return poll(false).fetched();
        }
        finally {
            this.polling.unlock();
        }
    }

    private PollResult poll() {
        return poll(isLongPolling());
    }

    private PollResult poll(boolean hold) {
        URI endpoint = this.endpoint.get();
        if (endpoint == null) {
            logger.debug("Not polling, the poll endpoint of the SSF stream is not known yet");
            return PollResult.NO_ENDPOINT;
        }
        if (Instant.now().isBefore(this.pausedUntil)) {
            logger.debug("Not polling, the SSF transmitter asked to wait until " + this.pausedUntil);
            return PollResult.SKIPPED;
        }
        this.lastPollAt = Instant.now();
        String key = ackKey(endpoint);
        try {
            int fetched = 0;
            int settled = 0;
            List<String> failures = new ArrayList<>();
            boolean moreAvailable = true;
            for (int request = 0; moreAvailable && request < MAX_REQUESTS_PER_POLL; request++) {
                // only the first request of a poll is held, a backlog is fetched right
                // away
                Map<String, Object> response = poll(endpoint, key, this.maxEvents, !(hold && request == 0));
                Map<String, Object> sets = sets(response);
                int settledNow = process(key, sets, failures);
                settled += settledNow;
                fetched += sets.size();
                // more is only asked for after progress: SETs that were neither
                // acknowledged nor reported come back with the next request (RFC 8936,
                // section 2.4), which would fetch the same ones again
                moreAvailable = Boolean.TRUE.equals(response.get(SsfDeliveryProtocol.MORE_AVAILABLE)) && settledNow > 0;
            }
            if (!hold && pendingAckCount(key) > 0) {
                // acknowledge right away instead of with the next poll; a long poll sends
                // its next request at once anyway
                Map<String, Object> sets = sets(poll(endpoint, key, 0, true));
                settled += process(key, sets, failures);
                fetched += sets.size();
            }
            this.lastSuccessfulPollAt = Instant.now();
            // the poll itself succeeded; a SET that could not be processed for a reason
            // nobody expected still shows, in the health details for instance
            this.lastPollError = failures.isEmpty() ? null : failures.get(0);
            return new PollResult(fetched, settled, false, false);
        }
        catch (RuntimeException ex) {
            // shown by health checks: what the poller says itself, and the type of
            // anything else, whatever the type. A store of the application is asked
            // under a key that may be the poll endpoint, and may name that key in what
            // it throws, also in an exception of easyssf it made itself
            this.lastPollError = said(ex);
            throw ex;
        }
    }

    /**
     * The access token of the provider, which may be one of the application: what it
     * throws is said here, see
     * {@link SsfTransmitterTokenProvider#reasonOf(SsfTransmitterTokenProvider, RuntimeException)}.
     * @param invalidatePrevious whether the token the provider gave last is invalidated
     * first, as the transmitter refused it (HTTP 401)
     */
    private String accessToken(boolean invalidatePrevious) {
        try {
            if (invalidatePrevious) {
                this.tokenProvider.invalidate();
            }
            return this.tokenProvider.getAccessToken();
        }
        catch (RuntimeException ex) {
            throw new TokenFailedException(
                    "Poll request failed: " + SsfTransmitterTokenProvider.reasonOf(this.tokenProvider, ex), ex);
        }
    }

    /**
     * The access token goes to the endpoint, so the endpoint is held to the URI policy
     * first. Checked once per endpoint: the supplier returns the same one request after
     * request, and a changed one is checked again.
     * @throws IllegalArgumentException if the endpoint does not pass; the poll fails and
     * is tried again at the interval, and the message of the exception names the reason
     */
    private void checkEndpoint(URI endpoint) {
        if (endpoint.equals(this.checkedEndpoint)) {
            return;
        }
        try {
            this.uriPolicy.checkEndpoint(endpoint, "The poll endpoint");
        }
        catch (IllegalArgumentException ex) {
            // what the policy of easyssf says, which never names the URL: said by the
            // poller, so that it is what the log and the health show
            throw new RefusedEndpointException(ex.getMessage());
        }
        this.checkedEndpoint = endpoint;
    }

    /**
     * What ended a poll, for the log and for the last error the health shows: what the
     * poller says itself, and the type of anything else, whatever the type. A store of
     * the application is asked under a key that may be the poll endpoint and may name
     * that key in what it throws, also in an exception of easyssf it made itself; so the
     * poller goes by its own two exceptions and not by where an exception is from.
     */
    private static String said(RuntimeException ex) {
        return (ex instanceof PollFailedException || ex instanceof RefusedEndpointException) ? ex.getMessage()
                : ex.getClass().getName();
    }

    /**
     * @param failures collects what kept a SET from being processed that is not one of
     * the expected reasons
     * @return the number of SETs that were settled: acknowledged or reported as invalid,
     * so that the transmitter does not deliver them again
     */
    private int process(String key, Map<String, Object> sets, List<String> failures) {
        int settled = 0;
        for (Map.Entry<String, Object> set : sets.entrySet()) {
            try {
                if (process(key, set.getKey(), set.getValue())) {
                    settled++;
                }
            }
            catch (RuntimeException ex) {
                // a store that fails on this SET, for instance: not acknowledged, and the
                // SETs that came with it are processed all the same
                // by its type: a store of the application is asked under a key that may
                // be
                // the poll endpoint, and may name it in what it throws
                logger
                    .warn("Could not process polled SET " + abbreviate(set.getKey()) + ": " + ex.getClass().getName());
                // kept for the health: a handler of the application is named by its type
                failures.add("Could not process SET " + abbreviate(set.getKey()) + ": " + ex.getClass().getName());
            }
        }
        return settled;
    }

    /**
     * @return whether the SET was settled, see {@link #process(String, Map, List)}
     */
    private boolean process(String key, String jti, Object encodedSet) {
        String set = String.valueOf(encodedSet);
        // the key of a SET in the response is its jti (RFC 8936, section 2.4). A SET
        // listed
        // under another key would be acknowledged under a key that is not its own, so it
        // is reported under that key instead of handled; one that does not parse is left
        // to the verifier, which rejects it the same way
        String setJti = SsfSetClaims.unverifiedJti(set);
        if (setJti != null && !setJti.equals(jti)) {
            String message = "The SET has the jti '" + abbreviate(setJti) + "' but is listed under '" + abbreviate(jti)
                    + "'";
            logger.warn("Rejecting polled SET " + abbreviate(jti) + ": " + message);
            this.metrics.setReceived(this.transmitter, SsfDeliveryMethod.POLL, SsfReceiverMetrics.SetOutcome.INVALID);
            return record(key, SsfPendingAck.error(jti, SsfSetVerificationException.INVALID_REQUEST, message));
        }
        try {
            this.processor.process(set, SsfDeliveryMethod.POLL);
        }
        catch (SsfSetVerificationException ex) {
            logger.warn("Rejecting polled SET " + abbreviate(jti) + ": " + ex.getMessage());
            return record(key, SsfPendingAck.error(jti, ex.getErrorCode(), ex.getMessage()));
        }
        catch (SsfSetInProgressException ex) {
            // another instance is on it, the transmitter delivers the SET again
            logger.debug("Not acknowledging polled SET " + abbreviate(jti) + ": " + ex.getMessage());
            return false;
        }
        catch (SsfTransmitterUnavailableException | SsfEventHandlingException ex) {
            // not acknowledged, the transmitter delivers the SET again
            logger.warn("Could not process polled SET " + abbreviate(jti) + ": " + ex.getMessage());
            return false;
        }
        // not in the try above: what the store of acknowledgements throws is no word of
        // the processor, whatever its type
        return record(key, SsfPendingAck.ack(jti));
    }

    /**
     * The one method that sends a poll request, for a poll as well as for the
     * acknowledgements flushed on {@link #stop()}: the endpoint is checked here, so that
     * no path sends the access token around the policy.
     */
    private Map<String, Object> poll(URI endpoint, String key, int maxEvents, boolean returnImmediately) {
        return poll(endpoint, key, maxEvents, returnImmediately, null);
    }

    /**
     * @param deadline the {@link System#nanoTime()} by which the request has to be
     * answered, for the flush on {@link #stop()}; {@code null} for the timeout of the
     * client or of a long poll
     */
    private Map<String, Object> poll(URI endpoint, String key, int maxEvents, boolean returnImmediately,
            Long deadline) {
        checkEndpoint(endpoint);
        // what the poller keeps itself first, as a restart loses it; both count for the
        // batch
        List<SsfPendingAck> unstored = unstoredAcks(key, this.maxAckBatch);
        List<SsfPendingAck> pending = (unstored.size() < this.maxAckBatch)
                ? this.ackStore.pending(key, this.maxAckBatch - unstored.size()) : List.of();
        List<String> acks = new ArrayList<>();
        Map<String, Object> errors = new LinkedHashMap<>();
        for (SsfPendingAck ack : Stream.concat(unstored.stream(), pending.stream()).toList()) {
            if (ack.isError()) {
                Map<String, Object> error = new LinkedHashMap<>();
                error.put(SsfDeliveryProtocol.ERR, ack.errorCode());
                if (ack.errorDescription() != null) {
                    error.put(SsfDeliveryProtocol.DESCRIPTION, ack.errorDescription());
                }
                errors.put(ack.jti(), error);
            }
            else {
                acks.add(ack.jti());
            }
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put(SsfDeliveryProtocol.MAX_EVENTS, maxEvents);
        request.put(SsfDeliveryProtocol.RETURN_IMMEDIATELY, returnImmediately);
        if (!acks.isEmpty()) {
            request.put(SsfDeliveryProtocol.ACK, acks);
        }
        if (!errors.isEmpty()) {
            request.put(SsfDeliveryProtocol.SET_ERRS, errors);
        }
        long started = System.nanoTime();
        SsfHttpResponse httpResponse;
        Map<String, Object> response;
        try {
            String accessToken = accessToken(false);
            httpResponse = send(endpoint, request, returnImmediately, accessToken, deadline);
            if (httpResponse.status() == 401) {
                // the access token expired or was revoked: try once more with a new one.
                // A provider that has no other token, a configured one for example, is
                // not asked the same question twice
                String newAccessToken = accessToken(true);
                if (!Objects.equals(accessToken, newAccessToken)) {
                    httpResponse = send(endpoint, request, returnImmediately, newAccessToken, deadline);
                }
            }
            response = httpResponse.isSuccessful() ? pollResponse(httpResponse.body()) : Map.of();
        }
        catch (TokenFailedException ex) {
            // already in the words of the poller; a response that cannot be read is
            // said below, as every other reason the request failed for
            this.metrics.pollCompleted(this.transmitter, Duration.ofNanos(System.nanoTime() - started), false);
            throw ex;
        }
        catch (Exception ex) {
            this.metrics.pollCompleted(this.transmitter, Duration.ofNanos(System.nanoTime() - started), false);
            // without the endpoint, which is a URL of the transmitter and may hold a
            // token
            throw new PollFailedException("Poll request failed: " + SsfUris.reasonOf(ex), ex);
        }
        if (!httpResponse.isSuccessful()) {
            this.metrics.pollCompleted(this.transmitter, Duration.ofNanos(System.nanoTime() - started), false);
            pauseIfAsked(httpResponse);
            throw new PollFailedException("Poll request failed with status " + httpResponse.status(), null);
        }
        // only a poll response tells that the transmitter took the acknowledgements:
        // after
        // any other answer they stay pending and are sent again, which does no harm
        removeUnstoredAcks(key, unstored);
        if (!pending.isEmpty()) {
            this.ackStore.remove(key, pending.stream().map(SsfPendingAck::jti).toList());
        }
        this.metrics.pollCompleted(this.transmitter, Duration.ofNanos(System.nanoTime() - started), true);
        return response;
    }

    /**
     * RFC 8936, section 2.3: the response to a poll request is a JSON document with the
     * member {@code sets}, a JSON object that is empty if there are no SETs. Anything
     * else is not the answer of a poll endpoint: taken for "no SETs" it would let a
     * transmitter that does not deliver look like one that has nothing to deliver. An
     * empty body and a JSON object without {@code sets} are taken for that only where
     * {@link #setAllowEmptyResponse(boolean) the receiver was told to}.
     * @throws IllegalStateException if the body is not a poll response
     */
    private Map<String, Object> pollResponse(String body) {
        boolean empty = body == null || body.isBlank();
        Map<String, Object> response = null;
        if (!empty) {
            try {
                // the parser takes some documents that are no object for an empty one
                response = body.strip().startsWith("{") ? JSONObjectUtils.parse(body) : null;
            }
            catch (java.text.ParseException ex) {
                // not JSON
            }
            if (response == null) {
                throw new PollFailedException("the response is not a JSON object (RFC 8936, section 2.3)");
            }
        }
        if (empty || !response.containsKey(SsfDeliveryProtocol.SETS)) {
            if (!this.allowEmptyResponse) {
                throw new PollFailedException(empty ? "the response has no body (RFC 8936, section 2.3)"
                        : "the response has no 'sets' member (RFC 8936, section 2.3)");
            }
            if (this.emptyResponseSeen.compareAndSet(false, true)) {
                logger.warn("The poll endpoint answered " + (empty ? "without a body" : "without a 'sets' member")
                        + ", which is taken for a response without SETs as configured. RFC 8936, section 2.3 "
                        + "requires an empty 'sets' object; this is logged once.");
            }
            return empty ? Map.of() : response;
        }
        if (!(response.get(SsfDeliveryProtocol.SETS) instanceof Map<?, ?>)) {
            throw new PollFailedException(
                    "the 'sets' member of the response is not a JSON object (RFC 8936, " + "section 2.3)");
        }
        return response;
    }

    private SsfHttpResponse send(URI endpoint, Map<String, Object> request, boolean returnImmediately,
            String accessToken, Long deadline) throws java.io.IOException {
        SsfHttpRequest httpRequest = SsfHttpRequest.of("POST", endpoint)
            .withHeader("Accept", "application/json")
            .withBearerToken(accessToken)
            // a jti the transmitter sent with a surrogate that has no pair goes back as
            // it came, escaped; encoded as UTF-8 it would be another one
            .withJsonBody(SsfUnicode.escapeUnpairedSurrogates(JSONObjectUtils.toJSONString(request)));
        if (deadline != null) {
            // the time the flush on stop has left, so that a transmitter that does not
            // answer holds the shutdown up no longer than that
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new java.io.IOException("no time left for the request");
            }
            httpRequest = httpRequest.withTimeout(Duration.ofNanos(remaining));
        }
        else if (!returnImmediately && this.longPollingHold != null) {
            httpRequest = httpRequest.withTimeout(this.longPollingHold.plus(LONG_POLL_MARGIN));
        }
        return this.httpClient.send(httpRequest);
    }

    /**
     * Sends the pending acknowledgements with requests that ask for no SETs, best effort:
     * a request carries {@link #setMaxAckBatch(int) a batch}, so there are as many as it
     * takes, until one fails, one leaves as many pending as there were, the transmitter
     * asks to wait ({@code Retry-After}) or {@link #FLUSH_TIME} is over, which is also
     * the most a request waits for its response. What is left is sent with the next poll,
     * by a store that outlives the process, or delivered again by the transmitter.
     */
    private void flushAcks() {
        boolean locked = false;
        try {
            URI endpoint = this.endpoint.get();
            String key = ackKey(endpoint);
            if (key == null || pendingAckCount(key) == 0) {
                return;
            }
            locked = this.polling.tryLock();
            if (!locked) {
                return;
            }
            long deadline = System.nanoTime() + FLUSH_TIME.toNanos();
            int pending = pendingAckCount(key);
            while (pending > 0 && System.nanoTime() - deadline < 0) {
                // also a poller that stops keeps to what the transmitter asked for with
                // Retry-After (RFC 9110, section 10.2.3): the acknowledgements stay
                // pending
                if (Instant.now().isBefore(this.pausedUntil)) {
                    logger.debug("Not acknowledging, the SSF transmitter asked to wait until " + this.pausedUntil);
                    break;
                }
                poll(endpoint, key, 0, true, deadline);
                int left = pendingAckCount(key);
                if (left >= pending) {
                    break;
                }
                pending = left;
            }
            if (pending > 0) {
                logger.debug(
                        "Stopping with " + pending + " pending acknowledgement(s), they are sent with the next poll");
            }
            else {
                logger.debug("Acknowledged the pending SETs before stopping");
            }
        }
        catch (RuntimeException ex) {
            // best effort: neither the transmitter nor a store that fails, a database
            // that
            // is shutting down for instance, keeps the poller from stopping
            logger.debug("Could not acknowledge the pending SETs before stopping, they are sent with the next poll: "
                    + ex.getClass().getName());
        }
        finally {
            if (locked) {
                this.polling.unlock();
            }
        }
    }

    private String ackKey(URI endpoint) {
        if (this.transmitter != null) {
            return this.transmitter;
        }
        return (endpoint != null) ? endpoint.toString() : null;
    }

    private void pauseIfAsked(SsfHttpResponse response) {
        int status = response.status();
        String retryAfter = response.header("Retry-After");
        Duration pause = null;
        if ((status == 429 || status == 503) && retryAfter != null) {
            try {
                pause = Duration.ofSeconds(Long.parseLong(retryAfter.trim()));
            }
            catch (NumberFormatException invalid) {
                // a date instead of seconds: treated like no header
            }
        }
        if (pause == null && status == 429) {
            pause = this.rateLimitFallback;
        }
        if (pause != null) {
            this.pausedUntil = Instant.now().plus((pause.compareTo(this.maxPause) < 0) ? pause : this.maxPause);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> sets(Map<String, Object> response) {
        return (response.get(SsfDeliveryProtocol.SETS) instanceof Map<?, ?> sets) ? (Map<String, Object>) sets
                : Map.of();
    }

    /**
     * @param fetched the number of SETs the transmitter returned
     * @param settled the number of them that were acknowledged or reported as invalid
     */
    private record PollResult(
            int fetched,
            int settled,
            boolean skipped,
            boolean endpointUnknown
    ) {

        static final PollResult SKIPPED = new PollResult(0, 0, true, false);

        static final PollResult NO_ENDPOINT = new PollResult(0, 0, true, true);

    }

    /**
     * A poll endpoint the policy refuses, in the words of the policy, which do not name
     * it.
     */
    private static final class RefusedEndpointException extends IllegalArgumentException {

        private static final long serialVersionUID = 1L;

        RefusedEndpointException(String message) {
            super(message);
        }

    }

    /**
     * A poll that failed, said by the poller itself: what it says is what is kept as the
     * last error of the poller, see {@link #said(RuntimeException)}. Anything else that
     * ends a poll, an exception of a store or a handler of the application, is kept by
     * its type.
     */
    private static class PollFailedException extends IllegalStateException {

        private static final long serialVersionUID = 1L;

        PollFailedException(String message) {
            super(message);
        }

        PollFailedException(String message, Throwable cause) {
            super(message, cause);
        }

    }

    /**
     * A poll that failed as the token provider did, which the poller has already said in
     * full.
     */
    private static final class TokenFailedException extends PollFailedException {

        private static final long serialVersionUID = 1L;

        TokenFailedException(String message, Throwable cause) {
            super(message, cause);
        }

    }

}
