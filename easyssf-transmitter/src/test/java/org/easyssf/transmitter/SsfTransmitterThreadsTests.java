package org.easyssf.transmitter;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.thread.SsfTransmitterThreads;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The threads a transmitter starts come from where the application says.
 */
class SsfTransmitterThreadsTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final Runnable NOTHING = () -> {
    };

    /**
     * Notes which threads were asked for and which of them ran something.
     */
    private static final class Managed implements SsfTransmitterThreads {

        private final Set<String> started = ConcurrentHashMap.newKeySet();

        private ThreadFactory named(String name) {
            return (task) -> Thread.ofPlatform().daemon().name("app-" + name).unstarted(() -> {
                this.started.add(name);
                task.run();
            });
        }

        @Override
        public ThreadFactory inactivityCheck(String issuer) {
            return named("inactivity " + issuer);
        }

        @Override
        public ThreadFactory outboxTimer(String kind) {
            return named("timer " + kind);
        }

        @Override
        public ThreadFactory outboxTick(String kind) {
            return named("tick " + kind);
        }

        @Override
        public ThreadFactory outboxDelivery(String kind) {
            return named("delivery " + kind);
        }

    }

    @Test
    void threadsOfTheTransmitterAreVirtualAndNamedByWhatTheyDo() {
        SsfTransmitterThreads threads = SsfTransmitterThreads.DEFAULTS;
        assertThat(threads.inactivityCheck(ISSUER).newThread(NOTHING).getName())
            .isEqualTo("easyssf-transmitter-inactivity-" + ISSUER);
        assertThat(threads.outboxTimer("ssf-push").newThread(NOTHING).getName())
            .isEqualTo("easyssf-transmitter-outbox-ssf-push");
        assertThat(threads.outboxTick("ssf-push").newThread(NOTHING).getName())
            .isEqualTo("easyssf-transmitter-outbox-ssf-push-tick-0");
        assertThat(threads.outboxDelivery("ssf-push").newThread(NOTHING).getName())
            .isEqualTo("easyssf-transmitter-outbox-ssf-push-delivery-0");
        for (ThreadFactory factory : List.of(threads.inactivityCheck(ISSUER), threads.outboxTimer("ssf-push"),
                threads.outboxTick("ssf-push"), threads.outboxDelivery("ssf-push"))) {
            assertThat(factory.newThread(NOTHING).isVirtual()).isTrue();
        }
    }

    @Test
    void transmitterStartsItsThreadsWhereTheApplicationSays() {
        Managed threads = new Managed();
        RecordingSetPusher pusher = new RecordingSetPusher();
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).inactivityTimeout(Duration.ofHours(1)).build(),
                    NimbusSsfSetSigner.generate())
            .threads(threads)
            .pusher(pusher)
            .build()) {
            transmitter.streamManagementService()
                .createStream("acme", SsfStreamRequest.push(URI.create("https://acme.example/push"), null,
                        List.of("CaepSessionRevoked"), null));
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null),
                    SsfSubject.from(SsfSubjectIdentifiers.issSub(ISSUER, "user-1")));
            // the SET is pushed on a thread of the application
            await().atMost(Duration.ofSeconds(10)).until(() -> pusher.pushes.size() == 1);
            assertThat(threads.started).contains("inactivity " + ISSUER, "timer ssf-push", "tick ssf-push");
        }
    }

}
