package org.easyssf.receiver.thread;

import java.util.List;
import java.util.concurrent.ThreadFactory;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SsfReceiverThreadsTests {

    private static final Runnable NOTHING = () -> {
    };

    @Test
    void threadsOfTheReceiverAreNamedAndDoNotKeepTheJvmAlive() {
        SsfReceiverThreads threads = SsfReceiverThreads.DEFAULTS;
        assertThat(threads.poller().newThread(NOTHING).getName()).isEqualTo("easyssf-receiver-poller");
        assertThat(threads.streamRegistrar().newThread(NOTHING).getName())
            .isEqualTo("easyssf-receiver-stream-registrar");
        assertThat(threads.claimRenewal().newThread(NOTHING).getName()).isEqualTo("easyssf-receiver-claim-renewal");
        assertThat(threads.httpTimeout().newThread(NOTHING).getName()).isEqualTo("easyssf-receiver-http-timeout");
        assertThat(threads.storeCleanup().newThread(NOTHING).getName()).isEqualTo("easyssf-receiver-jdbc-cleanup");
        for (ThreadFactory factory : List.of(threads.poller(), threads.streamRegistrar(), threads.claimRenewal(),
                threads.httpTimeout(), threads.storeCleanup())) {
            assertThat(factory.newThread(NOTHING).isDaemon()).isTrue();
        }
        assertThat(threads.streamRegistrar().newThread(NOTHING).isVirtual()).isTrue();
    }

    @Test
    void applicationThatManagesItsThreadsChangesTheOnesItCaresFor() {
        SsfReceiverThreads threads = new SsfReceiverThreads() {
            @Override
            public ThreadFactory poller() {
                return Thread.ofVirtual().name("app-poller").factory();
            }
        };
        assertThat(threads.poller().newThread(NOTHING).getName()).isEqualTo("app-poller");
        assertThat(threads.poller().newThread(NOTHING).isVirtual()).isTrue();
        assertThat(threads.claimRenewal().newThread(NOTHING).getName()).isEqualTo("easyssf-receiver-claim-renewal");
    }

}
