package org.easyssf.receiver.stream;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.locks.ReentrantLock;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.receiver.thread.SsfReceiverThreads;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Makes the stream of this receiver known after {@link #start()}, without holding the
 * startup of the application up: the transmitter is called in the background and retried
 * until it answers.
 *
 * <p>
 * Either looks up a stream that was created at the transmitter by its identifier, or
 * manages the stream itself: it reuses the stream the receiver already has at the
 * transmitter, brings it in line with the desired configuration, or creates it. The
 * delivery of a push stream with an {@code Authorization} header is sent to the
 * transmitter on every registration unless the transmitter returns that very header, so
 * that a changed header arrives.
 *
 * <p>
 * {@link #addListener Listeners} learn when the stream is registered;
 * {@code SsfTransmitter} uses that to have the poller fetch right away instead of an
 * interval later.
 */
public class SsfStreamRegistrar {

    private static final Logger logger = LoggerFactory.getLogger(SsfStreamRegistrar.class);

    private static final Duration MAX_RETRY_DELAY = Duration.ofSeconds(30);

    private final SsfStreamClient streamClient;

    private final SsfReceiverStream receiverStream;

    private final String streamId;

    private final SsfStreamRequest desiredStream;

    /**
     * What a stream is created with if it was asked for as a configuration, see
     * {@link #forManagedStream(SsfStreamClient, SsfReceiverStream, SsfStreamConfiguration)}.
     */
    private final SsfStreamConfiguration createdFrom;

    private boolean deleteOnShutdown;

    private Duration initialRetryDelay = Duration.ofSeconds(1);

    /** how long stop() waits for a registration in flight; the tests shorten it */
    private Duration stopTimeout = Duration.ofSeconds(5);

    private volatile ThreadFactory threadFactory = SsfReceiverThreads.DEFAULTS.streamRegistrar();

    /**
     * One registration in the background, from start() to its end: what a registration is
     * told apart by. Its thread is there for stop() to interrupt and to wait for, and for
     * nothing else: who runs a registration does not say which one it is, as the threads
     * come from a factory of the application.
     */
    private static final class Attempt {

        /**
         * Set by start() before the thread is started.
         */
        private Thread thread;

    }

    /**
     * Stands for a call of {@link #register()}, which is no registration in the
     * background, where one has to be named as the one that published.
     */
    private static final Attempt DIRECT = new Attempt();

    /**
     * The current registration in the background; a registration that finds another one
     * here, or none, was stopped and publishes nothing
     */
    private volatile Attempt current;

    /**
     * Who published the stream the receiver has, {@code null} once stop() ran: tells a
     * registration that outlived its stop() whether the one that followed has published
     * yet. Guarded by {@link #publication}.
     */
    private Attempt publishedBy;

    /**
     * Streams created by registrations that outlived their stop() while another
     * registration had already started, and so could not publish them. The registration
     * that follows adopts such a stream if it finds it, and deletes it once it publishes
     * another; stop() deletes what is left. Guarded by {@link #publication}.
     */
    private final List<String> unadoptedStreams = new ArrayList<>();

    /**
     * Streams whose deletion is under way, marked under {@link #publication} before the
     * lock is released for the call: a registration does not adopt one of them, a slow
     * delete would otherwise remove the stream a registration that followed uses.
     */
    private final Set<String> deletingStreams = new HashSet<>();

    /** start() and stop() are idempotent and safe to call from any thread */
    private final ReentrantLock lifecycle = new ReentrantLock();

    /**
     * Guards {@link #current} and the publication of a registration: stop() takes the
     * registration away under it, the registration checks that it is still the current
     * one and publishes under it, so a registration either publishes before stop()
     * proceeds or not at all. A lock of its own, as stop() must not hold it while it
     * waits for the registration thread.
     */
    private final ReentrantLock publication = new ReentrantLock();

    private volatile State state = State.NOT_STARTED;

    private volatile String lastError;

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    /**
     * Told when the stream was looked up or registered.
     */
    @FunctionalInterface
    public interface Listener {

        /**
         * The stream is registered: its configuration is known and the
         * {@code SsfReceiverStream} is set.
         * @param stream the stream as the transmitter has it
         */
        void streamRegistered(SsfStreamConfiguration stream);

    }

    /**
     * Where the registration stands.
     */
    public enum State {

        /** {@link SsfStreamRegistrar#start()} was not called yet. */
        NOT_STARTED,

        /**
         * The stream is being looked up or registered, with retries while the transmitter
         * cannot be reached.
         */
        REGISTERING,

        /** The stream is known and matches what the receiver wants. */
        REGISTERED,

        /**
         * The stream cannot be used, see {@link SsfStreamRegistrar#getLastError()}. Not
         * retried.
         */
        FAILED

    }

    /**
     * Looks up the stream with the given identifier.
     */
    public static SsfStreamRegistrar forExistingStream(SsfStreamClient streamClient, SsfReceiverStream receiverStream,
            String streamId) {
        SsfAssert.hasText(streamId, "streamId must not be empty");
        return new SsfStreamRegistrar(streamClient, receiverStream, streamId, null, null);
    }

    /**
     * Discovers, updates or creates the stream of the receiver.
     * @param desiredStream the stream the receiver wants to have, with its delivery
     * @deprecated use
     * {@link #forManagedStream(SsfStreamClient, SsfReceiverStream, SsfStreamRequest)};
     * kept for code written for 0.9.0 and removed in a release after 0.10.0. As it was
     * until 0.9.0, a stream is created with all members of the given configuration, also
     * ones this library does not know, and an existing one is updated with the delivery
     * as it is given, the events and the description only
     */
    @Deprecated(since = "0.10.0", forRemoval = true)
    public static SsfStreamRegistrar forManagedStream(SsfStreamClient streamClient, SsfReceiverStream receiverStream,
            SsfStreamConfiguration desiredStream) {
        SsfAssert.notNull(desiredStream, "desiredStream must not be null");
        SsfStreamRequest request = desiredStream.request();
        SsfAssert.isTrue(request.delivery().isPresent(), "desiredStream must name its delivery");
        return new SsfStreamRegistrar(streamClient, receiverStream, null, request, desiredStream);
    }

    /**
     * Discovers, updates or creates the stream of the receiver.
     * @param desiredStream the stream the receiver wants to have, with its delivery
     * @see SsfStreamRequest#push
     * @see SsfStreamRequest#poll
     */
    public static SsfStreamRegistrar forManagedStream(SsfStreamClient streamClient, SsfReceiverStream receiverStream,
            SsfStreamRequest desiredStream) {
        SsfAssert.notNull(desiredStream, "desiredStream must not be null");
        SsfAssert.isTrue(desiredStream.delivery().isPresent(), "desiredStream must name its delivery");
        return new SsfStreamRegistrar(streamClient, receiverStream, null, desiredStream, null);
    }

    private SsfStreamRegistrar(SsfStreamClient streamClient, SsfReceiverStream receiverStream, String streamId,
            SsfStreamRequest desiredStream, SsfStreamConfiguration createdFrom) {
        SsfAssert.notNull(streamClient, "streamClient must not be null");
        SsfAssert.notNull(receiverStream, "receiverStream must not be null");
        this.streamClient = streamClient;
        this.receiverStream = receiverStream;
        this.streamId = streamId;
        this.desiredStream = desiredStream;
        this.createdFrom = createdFrom;
    }

    /**
     * Whether a stream this receiver manages is deleted at the transmitter when the
     * application stops.
     */
    public void setDeleteOnShutdown(boolean deleteOnShutdown) {
        this.deleteOnShutdown = deleteOnShutdown;
    }

    /**
     * Adds a listener that is told whenever {@link #register()} succeeded, on the thread
     * that registered the stream. A listener that throws is logged and does not keep the
     * stream from being used.
     */
    public void addListener(Listener listener) {
        SsfAssert.notNull(listener, "listener must not be null");
        this.listeners.add(listener);
    }

    /**
     * How long {@link #stop()} waits for a registration in flight, 5 seconds by default.
     * A registration that takes longer, because its HTTP client does not answer the
     * interrupt, is left to finish on its own and publishes nothing.
     */
    void setStopTimeout(Duration stopTimeout) {
        SsfAssert.isTrue(stopTimeout != null && stopTimeout.isPositive(), "stopTimeout must be positive");
        this.stopTimeout = stopTimeout;
    }

    public void setInitialRetryDelay(Duration initialRetryDelay) {
        SsfAssert.isTrue(initialRetryDelay != null && initialRetryDelay.isPositive(),
                "initialRetryDelay must be positive");
        this.initialRetryDelay = initialRetryDelay;
    }

    /**
     * Sets what creates the thread {@link #start()} registers on, for a framework that
     * manages its threads. By default a virtual thread named
     * {@code easyssf-receiver-stream-registrar}. {@link #stop()} interrupts the thread,
     * so the factory must not hand out threads that swallow interrupts.
     */
    public void setThreadFactory(ThreadFactory threadFactory) {
        SsfAssert.notNull(threadFactory, "threadFactory must not be null");
        this.threadFactory = threadFactory;
    }

    /**
     * Starts looking up or registering the stream in the background. Calling it again
     * while a registration runs has no effect.
     */
    public void start() {
        this.lifecycle.lock();
        try {
            if (this.current != null) {
                return;
            }
            this.state = State.REGISTERING;
            Attempt attempt = new Attempt();
            attempt.thread = this.threadFactory.newThread(() -> registerWithRetries(attempt));
            this.publication.lock();
            try {
                this.current = attempt;
            }
            finally {
                this.publication.unlock();
            }
            attempt.thread.start();
        }
        finally {
            this.lifecycle.unlock();
        }
    }

    public State getState() {
        return this.state;
    }

    /**
     * @return why the last attempt to look up or register the stream failed, {@code null}
     * if it succeeded or none was made yet
     */
    public String getLastError() {
        return this.lastError;
    }

    /**
     * Stops the background registration and deletes the stream if asked to.
     * @see #setDeleteOnShutdown(boolean)
     */
    public void stop() {
        this.lifecycle.lock();
        try {
            Attempt stopped;
            boolean published;
            List<String> unadopted;
            // a publication in progress completes first, so that the stream it publishes
            // is the one deleted below; none starts afterwards
            this.publication.lock();
            try {
                stopped = this.current;
                this.current = null;
                published = this.publishedBy != null;
                this.publishedBy = null;
                unadopted = List.copyOf(this.unadoptedStreams);
                this.unadoptedStreams.clear();
                this.deletingStreams.addAll(unadopted);
            }
            finally {
                this.publication.unlock();
            }
            if (stopped != null) {
                Thread thread = stopped.thread;
                thread.interrupt();
                try {
                    // a registration in flight ends with the interrupted call; one that
                    // completes regardless sees it is no longer current and publishes
                    // nothing
                    if (!thread.join(this.stopTimeout)) {
                        logger.warn("The registration of the SSF stream is still in progress");
                    }
                }
                catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            // the receiver keeps the stream after stop(), so only one published since the
            // last stop() is deleted, not one a previous stop() deleted already
            String registeredStreamId = this.receiverStream.getStreamId();
            if (this.deleteOnShutdown && this.desiredStream != null && published && registeredStreamId != null) {
                try {
                    this.streamClient.deleteStream(registeredStreamId);
                    logger.info("Deleted SSF stream " + registeredStreamId);
                }
                catch (RuntimeException ex) {
                    logger.warn("Could not delete SSF stream " + registeredStreamId + ": "
                            + SsfUris.withoutUrlSecrets(ex.getMessage()));
                }
            }
            deleteOrphans(unadopted);
        }
        finally {
            this.lifecycle.unlock();
        }
    }

    public boolean isRunning() {
        return this.current != null;
    }

    private void registerWithRetries(Attempt attempt) {
        Thread thread = Thread.currentThread();
        Duration delay = this.initialRetryDelay;
        while (!thread.isInterrupted()) {
            try {
                Registration registration = lookUp();
                // decided under the lock, deleted after it: a slow transmitter must not
                // hold up stop()
                List<String> orphans = new ArrayList<>();
                this.publication.lock();
                try {
                    if (this.current == attempt) {
                        orphans = publish(registration, attempt);
                    }
                    else if (this.current == null) {
                        // stopped while the transmitter was called: the result is not
                        // published, and a stream created on the way is not left behind
                        if (registration.created() && this.deleteOnShutdown) {
                            orphans.add(registration.stream().streamId());
                        }
                    }
                    else if (registration.created() && this.deleteOnShutdown) {
                        // stopped and started again while the transmitter was called,
                        // because stop() gave up waiting: the registration that followed
                        // adopts the stream created on the way if it finds it, so it is
                        // not deleted on the spot. Once the other has published, the
                        // stream it uses is known: any other is an orphan.
                        String streamId = registration.stream().streamId();
                        if (this.publishedBy != this.current) {
                            // the other has not published yet, it decides on publishing
                            this.unadoptedStreams.add(streamId);
                            logger.debug("A registration that outlived its stop() leaves SSF stream " + streamId
                                    + " to the one that followed");
                        }
                        else if (!streamId.equals(this.receiverStream.getStreamId())) {
                            orphans.add(streamId);
                        }
                    }
                    this.deletingStreams.addAll(orphans);
                }
                finally {
                    this.publication.unlock();
                }
                deleteOrphans(orphans);
                return;
            }
            catch (SsfStreamIssuerMismatchException ex) {
                // trying again would only find or create the same stream
                this.publication.lock();
                try {
                    if (this.current == attempt) {
                        logger.error("Not using the SSF stream: " + SsfUris.withoutUrlSecrets(ex.getMessage()));
                        this.lastError = SsfUris.withoutUrlSecrets(ex.getMessage());
                        this.state = State.FAILED;
                    }
                }
                finally {
                    this.publication.unlock();
                }
                return;
            }
            catch (RuntimeException ex) {
                // the check and the report go together under the lock, so that a
                // registration stopped meanwhile, possibly replaced, reports no error of
                // its own over the one that followed
                this.publication.lock();
                try {
                    if (this.current != attempt) {
                        return;
                    }
                    this.lastError = SsfUris.withoutUrlSecrets(ex.getMessage());
                }
                finally {
                    this.publication.unlock();
                }
                logger.warn("Could not set up the SSF stream, trying again in " + delay.toSeconds() + "s: "
                        + SsfUris.withoutUrlSecrets(ex.getMessage()));
                // not the exception itself: a cause may name a URL with its query
                logger.debug("Cause of the failed SSF stream setup: " + SsfUris.describe(ex));
            }
            try {
                Thread.sleep(delay);
            }
            catch (InterruptedException ex) {
                return;
            }
            delay = (delay.multipliedBy(2).compareTo(MAX_RETRY_DELAY) < 0) ? delay.multipliedBy(2) : MAX_RETRY_DELAY;
        }
    }

    /**
     * Looks up or registers the stream once, on the calling thread, and publishes it.
     * @return the stream
     * @throws SsfStreamException if the transmitter could not be called
     * @throws SsfStreamIssuerMismatchException if the stream has another issuer than the
     * transmitter; a stream created on the way is deleted again
     */
    public SsfStreamConfiguration register() {
        Registration registration = lookUp();
        deleteOrphans(publish(registration, DIRECT));
        return registration.stream();
    }

    /**
     * The outcome of a look-up: the stream, and whether it was created on the way.
     */
    private record Registration(
            SsfStreamConfiguration stream,
            String action,
            boolean created
    ) {
    }

    @SuppressWarnings("removal")
    private SsfStreamConfiguration create() {
        return (this.createdFrom != null) ? this.streamClient.createStream(this.createdFrom)
                : this.streamClient.createStream(this.desiredStream);
    }

    /**
     * As until 0.9.0: the delivery with all its members, also ones this library does not
     * know, the events and the description.
     */
    @SuppressWarnings("removal")
    private SsfStreamConfiguration update(String streamId) {
        if (this.createdFrom == null) {
            return this.streamClient.updateStream(streamId, this.desiredStream);
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("delivery", this.createdFrom.claims().get("delivery"));
        changes.put("events_requested", this.createdFrom.eventsRequested());
        if (this.createdFrom.description() != null) {
            changes.put("description", this.createdFrom.description());
        }
        return this.streamClient.updateStream(streamId, changes);
    }

    private Registration lookUp() {
        if (this.desiredStream == null) {
            return new Registration(this.streamClient.getStream(this.streamId), "Using", false);
        }
        List<SsfStreamConfiguration> streams = this.streamClient.getStreams();
        Set<String> deleting = deletingStreams();
        SsfStreamDelivery desiredDelivery = this.desiredStream.delivery().orElseThrow();
        SsfStreamConfiguration existing = streams.stream()
            .filter((stream) -> !deleting.contains(stream.streamId()))
            .filter((stream) -> desiredDelivery.hasSameTargetAs(stream.delivery()))
            .findFirst()
            .orElse(null);
        if (existing != null && existing.satisfies(this.desiredStream)) {
            return new Registration(existing, "Using existing", false);
        }
        if (existing != null) {
            return new Registration(update(existing.streamId()), "Updated", false);
        }
        try {
            return new Registration(create(), "Created", true);
        }
        catch (SsfStreamIssuerMismatchException ex) {
            // the stream was created but must not be used, and trying again would only
            // create another one
            deleteQuietly(ex.getStream().streamId());
            throw ex;
        }
        catch (SsfStreamException ex) {
            // the transmitter allows a single stream per receiver and it is configured
            // differently
            if (ex.getStatusCode() != 409 || streams.size() != 1 || deleting.contains(streams.getFirst().streamId())) {
                throw ex;
            }
            return new Registration(update(streams.getFirst().streamId()), "Updated", false);
        }
    }

    /**
     * Publishes the stream and tells the listeners.
     * @param by the registration that publishes, {@link #DIRECT} for a call of
     * {@link #register()}
     * @return the streams of stopped registrations the caller deletes, once it no longer
     * holds the {@link #publication} lock: those not adopted, as the receiver uses this
     * one
     */
    private List<String> publish(Registration registration, Attempt by) {
        SsfStreamConfiguration stream = registration.stream();
        List<String> orphans = new ArrayList<>();
        // under the lock for a direct call of register() as well; it is reentrant for the
        // registration thread, which holds it already
        this.publication.lock();
        try {
            if (this.deletingStreams.contains(stream.streamId())) {
                // found by the look-up before a delete marked it: looked up again
                throw new SsfStreamException("SSF stream " + stream.streamId() + " is being deleted", 0, null);
            }
            this.receiverStream.setConfiguration(stream);
            this.publishedBy = by;
            for (String unadopted : this.unadoptedStreams) {
                if (!unadopted.equals(stream.streamId())) {
                    orphans.add(unadopted);
                }
            }
            this.unadoptedStreams.clear();
            this.deletingStreams.addAll(orphans);
        }
        finally {
            this.publication.unlock();
        }
        logger.info(registration.action() + " SSF stream " + stream.streamId() + " (delivery " + stream.deliveryMethod()
                + " " + ((stream.deliveryEndpointUrl() != null) ? SsfUris.forMessage(stream.deliveryEndpointUrl()) : "")
                + ", events " + stream.eventsDelivered().stream().map(SsfEventTypes::aliasOf).toList() + ", audience "
                + stream.audience() + ")");
        this.lastError = null;
        this.state = State.REGISTERED;
        for (Listener listener : this.listeners) {
            try {
                listener.streamRegistered(stream);
            }
            catch (RuntimeException ex) {
                logger.warn("A listener failed on the registration of SSF stream " + stream.streamId() + ": " + ex);
                logger.debug("Cause of the failed listener", ex);
            }
        }
        return orphans;
    }

    /**
     * Deletes streams that registrations created and the receiver does not use; called
     * without the {@link #publication} lock, as the transmitter may be slow.
     */
    private void deleteOrphans(List<String> orphans) {
        for (String streamId : orphans) {
            logger.info("Deleting SSF stream " + streamId + ", created by a registration that was stopped before it "
                    + "could publish it");
            try {
                deleteQuietly(streamId);
            }
            finally {
                this.publication.lock();
                try {
                    this.deletingStreams.remove(streamId);
                }
                finally {
                    this.publication.unlock();
                }
            }
        }
    }

    /**
     * @return the streams a delete is under way for, to leave them out of a look-up
     */
    private Set<String> deletingStreams() {
        this.publication.lock();
        try {
            return Set.copyOf(this.deletingStreams);
        }
        finally {
            this.publication.unlock();
        }
    }

    private void deleteQuietly(String streamId) {
        try {
            this.streamClient.deleteStream(streamId);
        }
        catch (RuntimeException ex) {
            logger.warn("Could not delete SSF stream " + streamId + ": " + SsfUris.withoutUrlSecrets(ex.getMessage()));
        }
    }

}
