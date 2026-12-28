package org.easyssf.transmitter.thread;

import java.util.concurrent.ThreadFactory;

/**
 * Where the threads of a transmitter come from: a method for every thread the transmitter
 * starts by itself, each with what the transmitter does when nobody says otherwise. An
 * application that manages its threads implements the methods it cares for and gives this
 * to the builder of the transmitter, or declares it as a bean with the Spring Boot
 * starter: to name the threads its way, to choose between virtual and platform threads,
 * or to take them from a factory of its container.
 *
 * <p>
 * By default all of them are virtual threads: they wait for the clock, the database and
 * receivers. The transmitter interrupts its timers to stop, so a factory must not hand
 * out threads that swallow an interrupt. Threads a request of a receiver arrives on are
 * the application's already.
 */
public interface SsfTransmitterThreads {

    /**
     * What the transmitter does by itself.
     */
    SsfTransmitterThreads DEFAULTS = new SsfTransmitterThreads() {
    };

    /**
     * The one thread that looks for streams whose receiver went quiet, for a transmitter
     * with an inactivity timeout (SSF 1.0, section 8.1.1).
     * @param issuer the issuer of the transmitter
     * @return by default virtual threads named {@code easyssf-transmitter-inactivity-}
     * and the issuer
     */
    default ThreadFactory inactivityCheck(String issuer) {
        return Thread.ofVirtual().name("easyssf-transmitter-inactivity-" + issuer).factory();
    }

    /**
     * The one thread that wakes the drainer of an outbox every interval; it sleeps and
     * does no work itself.
     * @param kind the kind of entries the outbox is drained of, {@code ssf-push} or
     * {@code ssf-poll}
     * @return by default virtual threads named {@code easyssf-transmitter-outbox-} and
     * the kind
     */
    default ThreadFactory outboxTimer(String kind) {
        return Thread.ofVirtual().name("easyssf-transmitter-outbox-" + kind).factory();
    }

    /**
     * The threads the ticks of a drainer run on: claiming what is due, delivering it and
     * recording the results. One tick runs at a time, on a thread of its own. Not asked
     * for a drainer that is given an executor.
     * @param kind the kind of entries the outbox is drained of
     * @return by default virtual threads named {@code easyssf-transmitter-outbox-} and
     * the kind, {@code -tick-} and a number
     */
    default ThreadFactory outboxTick(String kind) {
        return Thread.ofVirtual().name("easyssf-transmitter-outbox-" + kind + "-tick-", 0).factory();
    }

    /**
     * The threads a tick pushes to several streams on at the same time, a thread for each
     * stream, for an outbox with a delivery concurrency above one.
     * @param kind the kind of entries the outbox is drained of
     * @return by default virtual threads named {@code easyssf-transmitter-outbox-} and
     * the kind, {@code -delivery-} and a number
     */
    default ThreadFactory outboxDelivery(String kind) {
        return Thread.ofVirtual().name("easyssf-transmitter-outbox-" + kind + "-delivery-", 0).factory();
    }

    /**
     * @param issuer the issuer of the transmitter
     * @return makes the thread that puts right what waits for the streams of a
     * transmitter, when a publisher could not: it lives while there is something to put
     * right
     */
    default ThreadFactory streamReconciler(String issuer) {
        return Thread.ofVirtual().name("easyssf-transmitter-reconciler-" + issuer).factory();
    }

}
