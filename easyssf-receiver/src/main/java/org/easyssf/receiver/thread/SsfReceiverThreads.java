package org.easyssf.receiver.thread;

import java.util.concurrent.ThreadFactory;

/**
 * Where the threads of a receiver come from: a method for every thread the receiver
 * starts by itself, each with what the receiver does when nobody says otherwise. An
 * application that manages its threads implements the methods it cares for and gives the
 * factories to the parts that take them, as the Spring Boot starter does with a bean of
 * this type: to name the threads its way, to choose between virtual and platform threads,
 * or to take them from a factory of its container.
 *
 * <p>
 * Every factory is asked for few threads that live long: each runs a loop or a timer. The
 * receiver interrupts them to stop, so a factory must not hand out threads that swallow
 * an interrupt. Threads a request arrives on, such as the one of a push, are the
 * application's already.
 */
public interface SsfReceiverThreads {

    /**
     * What the receiver does by itself.
     */
    SsfReceiverThreads DEFAULTS = new SsfReceiverThreads() {
    };

    /**
     * The thread a {@code SsfPoller} polls a transmitter on (RFC 8936), one for each
     * transmitter that is polled. It blocks in the HTTP request and in sleeps only, so a
     * virtual thread does as well.
     * @return by default platform daemon threads named {@code easyssf-receiver-poller}
     */
    default ThreadFactory poller() {
        return Thread.ofPlatform().name("easyssf-receiver-poller").daemon().factory();
    }

    /**
     * The thread a {@code SsfStreamRegistrar} looks its stream up or creates it on, with
     * retries, when the application starts; it ends when the stream is there.
     * @return by default virtual threads named {@code easyssf-receiver-stream-registrar}
     */
    default ThreadFactory streamRegistrar() {
        return Thread.ofVirtual().name("easyssf-receiver-stream-registrar").factory();
    }

    /**
     * The one thread on which a {@code SsfSetProcessor} renews the claims of the SETs
     * whose handlers are still running.
     * @return by default platform daemon threads named
     * {@code easyssf-receiver-claim-renewal}
     */
    default ThreadFactory claimRenewal() {
        return Thread.ofPlatform().name("easyssf-receiver-claim-renewal").daemon().factory();
    }

    /**
     * The one thread that ends requests of {@code JdkSsfHttpClient} that take longer than
     * their timeout. It is shared by all clients of the JVM and is there only while
     * requests are under way.
     * @return by default platform daemon threads named
     * {@code easyssf-receiver-http-timeout}. It is applied with
     * {@code JdkSsfHttpClient.setTimeoutThreadFactory}; a client that is not told has a
     * thread named {@code easyssf-http-timeout}
     */
    default ThreadFactory httpTimeout() {
        return Thread.ofPlatform().name("easyssf-receiver-http-timeout").daemon().factory();
    }

    /**
     * The one thread that purges the expired rows of the JDBC stores of
     * {@code easyssf-receiver-jdbc}.
     * @return by default platform daemon threads named
     * {@code easyssf-receiver-jdbc-cleanup}
     */
    default ThreadFactory storeCleanup() {
        return Thread.ofPlatform().name("easyssf-receiver-jdbc-cleanup").daemon().factory();
    }

}
