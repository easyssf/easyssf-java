package org.easyssf.receiver.set;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.event.SsfEventHandlingException;
import org.easyssf.receiver.event.SsfSetInProgressException;
import org.easyssf.receiver.metrics.SsfReceiverMetrics;
import org.easyssf.receiver.set.SsfSetProcessor.Outcome;
import org.junit.jupiter.api.Test;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class SsfSetProcessorTests {

    private final List<String> handled = new ArrayList<>();

    private final List<RuntimeException> failures = new ArrayList<>();

    private final SsfSetVerifier verifier = (encodedSet) -> new SsfEventToken(encodedSet, "https://idp.example",
            Instant.now(), List.of(), Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of()), null, null, Map.of());

    private final SsfEventHandler recordingHandler = (context) -> this.handled.add(context.eventToken().jti());

    @Test
    void handsVerifiedSetToAllHandlers() {
        SsfSetProcessor processor = processor(this.recordingHandler, this.recordingHandler);
        assertThat(processor.process("jti-1")).isEqualTo(Outcome.HANDLED);
        assertThat(this.handled).containsExactly("jti-1", "jti-1");
    }

    @Test
    void skipsSetThatWasProcessedBefore() {
        SsfSetProcessor processor = processor(this.recordingHandler);
        assertThat(processor.process("jti-1")).isEqualTo(Outcome.HANDLED);
        assertThat(processor.process("jti-1")).isEqualTo(Outcome.DUPLICATE);
        assertThat(processor.process("jti-2")).isEqualTo(Outcome.HANDLED);
        assertThat(this.handled).containsExactly("jti-1", "jti-2");
    }

    @Test
    void processesDuplicatesWithoutDedupStore() {
        SsfSetProcessor processor = new SsfSetProcessor(this.verifier, null, List.of(this.recordingHandler));
        processor.process("jti-1");
        processor.process("jti-1");
        assertThat(this.handled).containsExactly("jti-1", "jti-1");
    }

    @Test
    void failingHandlerDoesNotKeepOthersFromHandlingAndAllowsRedelivery() {
        List<RuntimeException> failures = new ArrayList<>(List.of(new IllegalStateException("store is down")));
        SsfEventHandler failingOnce = (context) -> {
            if (!failures.isEmpty()) {
                throw failures.remove(0);
            }
        };
        SsfSetProcessor processor = processor(failingOnce, this.recordingHandler);
        assertThatExceptionOfType(SsfEventHandlingException.class).isThrownBy(() -> processor.process("jti-1"))
            .withCauseInstanceOf(IllegalStateException.class);
        assertThat(this.handled).containsExactly("jti-1");
        // the SET is delivered again and must not be skipped as a duplicate
        assertThat(processor.process("jti-1")).isEqualTo(Outcome.HANDLED);
        assertThat(this.handled).containsExactly("jti-1", "jti-1");
    }

    @Test
    void setBeingHandledElsewhereIsLeftForARedelivery() {
        SsfJtiDedupStore inProgress = new SsfJtiDedupStore() {
            @Override
            public Claim claim(org.easyssf.core.event.SsfEventToken eventToken) {
                return Claim.inProgress();
            }

            @Override
            public void processed(org.easyssf.core.event.SsfEventToken eventToken, Claim claim) {
            }

            @Override
            public void forget(org.easyssf.core.event.SsfEventToken eventToken, Claim claim) {
            }
        };
        SsfSetProcessor processor = new SsfSetProcessor(this.verifier, inProgress, List.of(this.recordingHandler));
        assertThatExceptionOfType(SsfSetInProgressException.class).isThrownBy(() -> processor.process("jti-1"))
            .withMessageContaining("another instance");
        assertThat(this.handled).isEmpty();
    }

    @Test
    void handledSetIsMarkedProcessedAndFailedOneForgotten() {
        InMemorySsfJtiDedupStore store = new InMemorySsfJtiDedupStore(10);
        this.failures.add(new IllegalStateException("store is down"));
        SsfEventHandler failingOnce = (context) -> {
            if (!this.failures.isEmpty()) {
                throw this.failures.remove(0);
            }
            this.handled.add(context.eventToken().jti());
        };
        SsfSetProcessor processor = new SsfSetProcessor(this.verifier, store, List.of(failingOnce));
        assertThatExceptionOfType(SsfEventHandlingException.class).isThrownBy(() -> processor.process("jti-1"));
        // forgotten: the redelivery is new, not in progress
        SsfJtiDedupStore.Claim claim = store.claim(this.verifier.verify("jti-1"));
        assertThat(claim.isNew()).isTrue();
        store.forget(this.verifier.verify("jti-1"), claim);
        assertThat(processor.process("jti-1")).isEqualTo(Outcome.HANDLED);
        assertThat(store.claim(this.verifier.verify("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.processed());
    }

    @Test
    void renewedClaimKeepsTheSetWhileAHandlerOutlivesTheLease() throws Exception {
        InMemorySsfJtiDedupStore store = new InMemorySsfJtiDedupStore(10);
        store.setLease(Duration.ofMillis(500));
        SlowHandler slow = new SlowHandler();
        try (SsfSetProcessor processor = new SsfSetProcessor(this.verifier, store, List.of(slow))) {
            processor.setClaimRenewal(Duration.ofMillis(100));
            Thread processing = Thread.ofVirtual().start(() -> processor.process("jti-1"));
            assertThat(slow.handling.await(10, TimeUnit.SECONDS)).isTrue();

            // twice the lease later the claim is still held, thanks to the renewals
            Thread.sleep(1000);
            assertThat(store.claim(this.verifier.verify("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.inProgress());

            slow.release.countDown();
            processing.join(Duration.ofSeconds(10));
            assertThat(store.claim(this.verifier.verify("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.processed());
        }
    }

    @Test
    void withoutRenewalAHandlerThatOutlivesTheLeaseLosesTheSet() throws Exception {
        InMemorySsfJtiDedupStore store = new InMemorySsfJtiDedupStore(10);
        store.setLease(Duration.ofMillis(200));
        SlowHandler slow = new SlowHandler();
        SsfSetProcessor processor = new SsfSetProcessor(this.verifier, store, List.of(slow));
        Thread processing = Thread.ofVirtual().start(() -> processor.process("jti-1"));
        assertThat(slow.handling.await(10, TimeUnit.SECONDS)).isTrue();

        // the lease passed: the SET is taken over
        Thread.sleep(400);
        SsfJtiDedupStore.Claim taker = store.claim(this.verifier.verify("jti-1"));
        assertThat(taker.isNew()).isTrue();

        // the late success is not recorded, the SET belongs to the taker
        slow.release.countDown();
        processing.join(Duration.ofSeconds(10));
        assertThat(store.claim(this.verifier.verify("jti-1"))).isEqualTo(SsfJtiDedupStore.Claim.inProgress());
    }

    @Test
    void dedupStoreEvictsOldestEntryWhenFull() {
        InMemorySsfJtiDedupStore store = new InMemorySsfJtiDedupStore(2);
        assertThat(store.claim(this.verifier.verify("jti-1")).isNew()).isTrue();
        assertThat(store.claim(this.verifier.verify("jti-2")).isNew()).isTrue();
        assertThat(store.claim(this.verifier.verify("jti-3")).isNew()).isTrue();
        assertThat(store.size()).isEqualTo(2);
        assertThat(store.claim(this.verifier.verify("jti-3")).isNew()).isFalse();
        assertThat(store.claim(this.verifier.verify("jti-1")).isNew()).isTrue();
    }

    @Test
    void rejectsSetWithCriticalSubjectMemberTheReceiverDoesNotUnderstand() {
        Map<String, Object> subjectId = Map.of("format", "complex", "user",
                Map.of("format", "email", "email", "alice@example.com"), "tenant",
                Map.of("format", "opaque", "id", "t1"), "custom", Map.of("format", "acme-custom", "ref", "x"));
        SsfSetVerifier verifier = (encodedSet) -> new SsfEventToken(encodedSet, "https://idp.example", Instant.now(),
                List.of(), Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of()), subjectId, null, Map.of());
        SsfSetProcessor processor = new SsfSetProcessor(verifier, null, List.of(this.recordingHandler));

        // nothing declared critical: anything goes
        assertThat(processor.process("jti-1")).isEqualTo(Outcome.HANDLED);

        // critical members this receiver models are fine, a critical member it does not
        // model is not
        processor.setCriticalSubjectMembers((issuer) -> List.of("tenant"));
        assertThat(processor.process("jti-2")).isEqualTo(Outcome.HANDLED);
        processor.setCriticalSubjectMembers((issuer) -> List.of("tenant", "custom"));
        assertThatExceptionOfType(SsfSetVerificationException.class).isThrownBy(() -> processor.process("jti-3"))
            .satisfies((ex) -> assertThat(ex.getErrorCode()).isEqualTo(SsfSetVerificationException.INVALID_REQUEST))
            .withMessageContaining("custom");

        // unless the application says it understands it
        processor.setUnderstoodSubjectMembers(Set.of("user", "tenant", "custom"));
        assertThat(processor.process("jti-4")).isEqualTo(Outcome.HANDLED);
        // a critical member that is absent from the subject does not matter
        processor.setCriticalSubjectMembers((issuer) -> List.of("device"));
        assertThat(processor.process("jti-5")).isEqualTo(Outcome.HANDLED);
        assertThat(this.handled).containsExactly("jti-1", "jti-2", "jti-4", "jti-5");
    }

    @Test
    void issuerOfARejectedSetIsOnlyReportedIfItIsATransmitterOfTheReceiver() {
        // the iss of a SET that does not verify is whatever its sender put there
        List<String> transmitters = new ArrayList<>();
        SsfReceiverMetrics metrics = new SsfReceiverMetrics() {

            @Override
            public void setReceived(String transmitter, SsfDeliveryMethod deliveryMethod, SetOutcome outcome) {
                transmitters.add(transmitter + " " + outcome);
            }

        };
        SsfSetVerifier rejecting = new SsfSetVerifier() {

            @Override
            public SsfEventToken verify(String encodedSet) {
                throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_KEY, "not signed");
            }

            @Override
            public boolean knowsIssuer(String issuer) {
                return "https://idp.example".equals(issuer);
            }

        };
        SsfSetProcessor processor = new SsfSetProcessor(rejecting, null, List.of());
        processor.setMetrics(metrics);
        for (String issuer : List.of("https://idp.example", "https://made-up-1.example", "https://made-up-2.example")) {
            String set = new PlainJWT(new JWTClaimsSet.Builder().issuer(issuer).build()).serialize();
            assertThatExceptionOfType(SsfSetVerificationException.class).isThrownBy(() -> processor.process(set));
        }
        assertThat(transmitters).containsExactly("https://idp.example INVALID", "null INVALID", "null INVALID");
    }

    private SsfSetProcessor processor(SsfEventHandler... handlers) {
        return new SsfSetProcessor(this.verifier, new InMemorySsfJtiDedupStore(100), List.of(handlers));
    }

    /**
     * A handler that waits until the test releases it.
     */
    private static final class SlowHandler implements SsfEventHandler {

        private final CountDownLatch handling = new CountDownLatch(1);

        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void handle(org.easyssf.receiver.event.SsfEventContext eventContext) {
            this.handling.countDown();
            try {
                assertThat(this.release.await(10, TimeUnit.SECONDS)).isTrue();
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

    }

}
