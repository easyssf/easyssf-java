package org.easyssf.transmitter;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamDelivery;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.stream.SsfStreamState;
import org.easyssf.core.stream.SsfStreamStatus;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.contract.TestClock;
import org.easyssf.transmitter.http.SsfEndpointRequest;
import org.easyssf.transmitter.http.SsfEndpointResponse;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.registry.SsfTransmitters;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfTransmitterException;
import org.easyssf.transmitter.stream.SsfTransmitterException.Reason;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONObjectUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNoException;

/**
 * How often a receiver may ask for a verification (SSF 1.0, sections 8.1.1 and 8.1.4.2),
 * and how many streams it may have (section 8.1.1.1).
 */
class SsfStreamRulesTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private final TestClock clock = new TestClock();

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    private SsfTransmitter transmitter;

    private SsfTransmitter transmitter(SsfTransmitterSettings.Builder settings) {
        this.transmitter = SsfTransmitter.builder(settings.build(), signer)
            .clock(this.clock)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build();
        return this.transmitter;
    }

    @AfterEach
    void close() {
        if (this.transmitter != null) {
            this.transmitter.close();
        }
    }

    private static SsfStreamRequest push(String... events) {
        return SsfStreamRequest.push(ENDPOINT, null, List.of(events), null);
    }

    private static SsfStreamRequest poll(String... events) {
        return SsfStreamRequest.poll(List.of(events), null);
    }

    private static void assertRefused(Reason reason, Runnable call) {
        assertThatExceptionOfType(SsfTransmitterException.class).isThrownBy(call::run)
            .satisfies((ex) -> assertThat(ex.getReason()).isEqualTo(reason));
    }

    // ---- verification requests

    @Test
    void verificationRequestedAgainTooSoonIsRefusedUntilTheIntervalHasPassed() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER));
        SsfStreamConfiguration stream = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        // what the receiver may count on is in the configuration of its stream
        assertThat(stream.minVerificationInterval()).isEqualTo(Duration.ofSeconds(60));

        transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "one");
        this.clock.advance(Duration.ofSeconds(59));
        assertThatExceptionOfType(SsfTransmitterException.class)
            .isThrownBy(
                    () -> transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "two"))
            .satisfies((ex) -> {
                assertThat(ex.getReason()).isEqualTo(Reason.TOO_MANY_REQUESTS);
                assertThat(ex.getRetryAfter()).isEqualTo(Duration.ofSeconds(1));
            });
        assertThat(this.pusher.pushes).hasSize(1);
        // a refused request does not start the interval anew
        this.clock.advance(Duration.ofSeconds(1));
        assertThatNoException().isThrownBy(
                () -> transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "three"));
        assertThat(this.pusher.pushes).hasSize(2);
    }

    @Test
    void verificationTheTransmitterSendsByItselfDoesNotCount() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER));
        SsfStreamConfiguration stream = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        transmitter.streamAdministrationService().sendVerification(stream.streamId());
        transmitter.streamAdministrationService().sendVerification(stream.streamId());
        assertThatNoException().isThrownBy(
                () -> transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "s"));
        assertThat(this.pusher.pushes).hasSize(3);
    }

    @Test
    void verificationIsNotLimitedWhenTheIntervalIsZero() {
        SsfTransmitter transmitter = transmitter(
                SsfTransmitterSettings.builder(ISSUER).minVerificationInterval(Duration.ZERO));
        SsfStreamConfiguration stream = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        assertThat(stream.minVerificationInterval()).isNull();
        for (int i = 0; i < 3; i++) {
            transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "s" + i);
        }
        assertThat(this.pusher.pushes).hasSize(3);
    }

    @Test
    void receiverWithAnIntervalOfItsOwnIsHeldToThatOne() {
        org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore receivers = new org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore();
        receivers.save(ISSUER,
                org.easyssf.transmitter.receiver.SsfReceiverRegistration.builder("patient")
                    .minVerificationInterval(Duration.ofMinutes(10))
                    .build());
        receivers.save(ISSUER,
                org.easyssf.transmitter.receiver.SsfReceiverRegistration.builder("trusted")
                    .minVerificationInterval(Duration.ZERO)
                    .build());
        io.micrometer.core.instrument.MeterRegistry registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .receiverRegistrationStore(receivers)
            .metrics(new org.easyssf.transmitter.metrics.MicrometerSsfTransmitterMetrics(registry))
            .clock(this.clock)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build();
        SsfStreamConfiguration patient = this.transmitter.streamManagementService()
            .createStream("patient", push("CaepSessionRevoked"));
        SsfStreamConfiguration trusted = this.transmitter.streamManagementService()
            .createStream("trusted", push("CaepSessionRevoked"));
        SsfStreamConfiguration other = this.transmitter.streamManagementService()
            .createStream("other", push("CaepSessionRevoked"));
        // each is told its own
        assertThat(patient.minVerificationInterval()).isEqualTo(Duration.ofMinutes(10));
        assertThat(trusted.minVerificationInterval()).isNull();
        assertThat(other.minVerificationInterval()).isEqualTo(Duration.ofSeconds(60));

        for (SsfStreamConfiguration stream : List.of(patient, trusted, other)) {
            this.transmitter.streamManagementService()
                .requestVerification(receiverOf(stream), stream.streamId(), "one");
        }
        this.clock.advance(Duration.ofMinutes(2));
        assertRefused(Reason.TOO_MANY_REQUESTS, () -> this.transmitter.streamManagementService()
            .requestVerification("patient", patient.streamId(), "two"));
        assertThatNoException().isThrownBy(() -> this.transmitter.streamManagementService()
            .requestVerification("trusted", trusted.streamId(), "two"));
        assertThatNoException().isThrownBy(
                () -> this.transmitter.streamManagementService().requestVerification("other", other.streamId(), "two"));

        // what was refused is counted apart from what was sent
        assertThat(registry.get("easyssf.transmitter.verifications")
            .tags("receiver", "patient", "outcome", "rate_limited")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("easyssf.transmitter.verifications")
            .tags("receiver", "patient", "outcome", "sent")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.find("easyssf.transmitter.verifications")
            .tags("receiver", "trusted", "outcome", "rate_limited")
            .counter()).isNull();
    }

    private String receiverOf(SsfStreamConfiguration stream) {
        return this.transmitter.streamAdministrationService()
            .findEventStream(stream.streamId())
            .orElseThrow()
            .receiver();
    }

    @Test
    void verificationRequestedTooSoonIsAnsweredWith429AndWhenToComeBack() throws Exception {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER));
        SsfStreamConfiguration stream = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        SsfTransmitterEndpoints endpoints = new SsfTransmitterEndpoints(SsfTransmitters.of(transmitter),
                new FixedTokenSsfReceiverAuthenticator("acme", "token"));
        String body = JSONObjectUtils.toJSONString(Map.of("stream_id", stream.streamId(), "state", "abc"));
        SsfEndpointRequest request = new SsfEndpointRequest("POST", URI.create(ISSUER + "/verify"), "Bearer token",
                body);

        assertThat(endpoints.handle(request).status()).isEqualTo(204);
        this.clock.advance(Duration.ofSeconds(15));
        SsfEndpointResponse refused = endpoints.handle(request);
        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.headers()).containsEntry("Retry-After", "45");
        assertThat(JSONObjectUtils.parse(refused.body())).containsEntry("err", "too_many_requests");
    }

    @Test
    void verificationRequestForADisabledStreamDoesNothingAndIsNotCounted() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER));
        SsfStreamConfiguration stream = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        transmitter.streamManagementService().updateStatus("acme", stream.streamId(), SsfStreamStatus.DISABLED, null);
        // SSF 1.0, section 8.1.2: a disabled stream transmits nothing and keeps nothing
        transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "disabled");
        transmitter.streamAdministrationService().sendVerification(stream.streamId());
        transmitter.streamManagementService().updateStatus("acme", stream.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(this.pusher.pushes).isEmpty();
        // nothing was sent that the receiver could ask for too often
        transmitter.streamManagementService().requestVerification("acme", stream.streamId(), "enabled");
        assertThat(this.pusher.pushes).hasSize(1);
    }

    @Test
    void receiverThatAgreedGetsVerificationEventsWhateverTheStatusOfItsStream() {
        InMemorySsfReceiverRegistrationStore agreed = new InMemorySsfReceiverRegistrationStore();
        for (String receiver : List.of("acme", "globex")) {
            agreed.save(ISSUER, SsfReceiverRegistration.builder(receiver).verificationRegardlessOfStatus(true).build());
        }
        this.transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).minVerificationInterval(Duration.ZERO).build(), signer)
            .receiverRegistrationStore(agreed)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build();
        SsfTransmitter transmitter = this.transmitter;
        SsfStreamConfiguration pushed = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        SsfStreamConfiguration polled = transmitter.streamManagementService()
            .createStream("globex", poll("CaepSessionRevoked"));
        SsfSubject user = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

        // SSF 1.0, section 8.1.4: a verification event may be sent at any time. Nothing
        // else goes to a paused stream
        transmitter.streamManagementService().updateStatus("acme", pushed.streamId(), SsfStreamStatus.PAUSED, null);
        transmitter.streamManagementService().updateStatus("globex", polled.streamId(), SsfStreamStatus.PAUSED, null);
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), user);
        transmitter.streamManagementService().requestVerification("acme", pushed.streamId(), "paused");
        transmitter.streamManagementService().requestVerification("globex", polled.streamId(), "paused");
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(sets(transmitter, "globex", polled)).hasSize(1);
        // and a later change of the stream does not hold it after all
        transmitter.streamManagementService()
            .updateStream("globex", polled.streamId(), SsfStreamRequest.poll(List.of("CaepSessionRevoked"), "changed"));
        assertThat(sets(transmitter, "globex", polled)).hasSize(1);

        // nor to a disabled one, which drops what was held
        transmitter.streamManagementService().updateStatus("acme", pushed.streamId(), SsfStreamStatus.DISABLED, null);
        transmitter.streamManagementService().requestVerification("acme", pushed.streamId(), "disabled");
        transmitter.streamAdministrationService().sendVerification(pushed.streamId());
        assertThat(this.pusher.pushes).hasSize(3);
    }

    @Test
    void onlyTheReceiverThatAgreedGetsVerificationEventsWhateverTheStatus() {
        InMemorySsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("agreed").verificationRegardlessOfStatus(true).build());
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("strict").verificationRegardlessOfStatus(false).build());
        RecordingSetPusher pushes = new RecordingSetPusher();
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).minVerificationInterval(Duration.ZERO).build(), signer)
            .receiverRegistrationStore(registrations)
            .pusher(pushes)
            .pushExecutor(Runnable::run)
            .build()) {
            // SSF 1.0, section 8.1.2 against 8.1.4: what the two sides agreed on holds
            // for
            // the receiver; the others, with a registration or without, get the letter
            int expected = 0;
            for (String receiver : List.of("agreed", "strict", "other")) {
                boolean regardless = receiver.equals("agreed");
                SsfStreamConfiguration pushed = transmitter.streamManagementService()
                    .createStream(receiver, push("CaepSessionRevoked"));
                transmitter.streamManagementService()
                    .updateStatus(receiver, pushed.streamId(), SsfStreamStatus.PAUSED, null);
                transmitter.streamManagementService().requestVerification(receiver, pushed.streamId(), "paused");
                expected += regardless ? 1 : 0;
                assertThat(pushes.pushes).as(receiver + " paused").hasSize(expected);
                // a later change of the paused stream does not send what was held
                transmitter.streamManagementService()
                    .updateStream(receiver, pushed.streamId(), push("CaepSessionRevoked"));
                assertThat(pushes.pushes).as(receiver + " changed").hasSize(expected);

                transmitter.streamManagementService()
                    .updateStatus(receiver, pushed.streamId(), SsfStreamStatus.DISABLED, null);
                transmitter.streamManagementService().requestVerification(receiver, pushed.streamId(), "disabled");
                expected += regardless ? 1 : 0;
                assertThat(pushes.pushes).as(receiver + " disabled").hasSize(expected);
            }
        }
    }

    @Test
    void polledStreamOfAReceiverThatAgreedHandsOutItsVerificationEventWhilePaused() {
        InMemorySsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("agreed").verificationRegardlessOfStatus(true).build());
        try (SsfTransmitter transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .receiverRegistrationStore(registrations)
            .build()) {
            for (String receiver : List.of("agreed", "other")) {
                SsfStreamConfiguration polled = transmitter.streamManagementService()
                    .createStream(receiver, poll("CaepSessionRevoked"));
                transmitter.streamManagementService()
                    .updateStatus(receiver, polled.streamId(), SsfStreamStatus.PAUSED, null);
                transmitter.streamManagementService().requestVerification(receiver, polled.streamId(), "paused");
                assertThat(sets(transmitter, receiver, polled)).hasSize(receiver.equals("agreed") ? 1 : 0);
            }
        }
    }

    @Test
    void registrationOfAReceiverNamesAnInactivityTimeoutOfItsOwn() {
        InMemorySsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("impatient").inactivityTimeout(Duration.ofMinutes(10)).build());
        registrations.save(ISSUER, SsfReceiverRegistration.builder("patient").inactivityTimeout(Duration.ZERO).build());
        // a second at least, or none
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfReceiverRegistration.builder("x").inactivityTimeout(Duration.ofMillis(500)));

        // a transmitter with an hour for all receivers
        this.transmitter = SsfTransmitter.builder(quietAfterAnHour().build(), signer)
            .clock(this.clock)
            .receiverRegistrationStore(registrations)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build();
        SsfStreamConfiguration impatient = this.transmitter.streamManagementService()
            .createStream("impatient", push("CaepSessionRevoked"));
        SsfStreamConfiguration patient = this.transmitter.streamManagementService()
            .createStream("patient", push("CaepSessionRevoked"));
        SsfStreamConfiguration other = this.transmitter.streamManagementService()
            .createStream("other", push("CaepSessionRevoked"));
        // SSF 1.0, section 8.1.1: each is told what holds for it
        assertThat(impatient.inactivityTimeout()).isEqualTo(Duration.ofMinutes(10));
        assertThat(patient.inactivityTimeout()).isNull();
        assertThat(other.inactivityTimeout()).isEqualTo(Duration.ofHours(1));

        this.clock.advance(Duration.ofMinutes(9));
        assertThat(this.transmitter.streamAdministrationService().expireInactiveStreams()).isEmpty();
        this.clock.advance(Duration.ofMinutes(1));
        assertThat(this.transmitter.streamAdministrationService().expireInactiveStreams())
            .extracting((stream) -> stream.receiver())
            .containsExactly("impatient");
        this.clock.advance(Duration.ofHours(2));
        assertThat(this.transmitter.streamAdministrationService().expireInactiveStreams())
            .extracting((stream) -> stream.receiver())
            .containsExactly("other");
        assertThat(this.transmitter.streamReaderService().getStatus("patient", patient.streamId()).status())
            .isEqualTo(SsfStreamStatus.ENABLED);
    }

    @Test
    void receiverWithATimeoutOfItsOwnExpiresAtATransmitterThatHasNone() {
        InMemorySsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("impatient").inactivityTimeout(Duration.ofMinutes(10)).build());
        this.transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .clock(this.clock)
            .receiverRegistrationStore(registrations)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build();
        SsfStreamConfiguration impatient = this.transmitter.streamManagementService()
            .createStream("impatient", poll("CaepSessionRevoked"));
        SsfStreamConfiguration other = this.transmitter.streamManagementService()
            .createStream("other", poll("CaepSessionRevoked"));
        assertThat(other.inactivityTimeout()).isNull();

        // a poll is activity: it is noted for the receiver that has a timeout
        this.clock.advance(Duration.ofMinutes(8));
        sets(this.transmitter, "impatient", impatient);
        this.clock.advance(Duration.ofMinutes(8));
        assertThat(this.transmitter.streamAdministrationService().expireInactiveStreams()).isEmpty();
        this.clock.advance(Duration.ofMinutes(3));
        assertThat(this.transmitter.streamAdministrationService().expireInactiveStreams())
            .extracting((stream) -> stream.receiver())
            .containsExactly("impatient");
        assertThat(this.transmitter.streamReaderService().getStatus("impatient", impatient.streamId()).status())
            .isEqualTo(SsfStreamStatus.PAUSED);
    }

    // ---- the status of a stream that was just created

    @Test
    void newStreamIsEnabledUnlessTheRegistrationOfItsReceiverSaysOtherwise() {
        InMemorySsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("reviewed").defaultStreamStatus(SsfStreamState.PAUSED).build());
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("closed").defaultStreamStatus(SsfStreamState.DISABLED).build());
        SsfSubject user = SsfSubject.email("user@example.com");
        RecordingSetPusher pushes = new RecordingSetPusher();
        try (SsfTransmitter transmitter = SsfTransmitter.builder(SsfTransmitterSettings.builder(ISSUER).build(), signer)
            .receiverRegistrationStore(registrations)
            .pusher(pushes)
            .pushExecutor(Runnable::run)
            .build()) {
            // a stream delivers from the start, also for a receiver without a
            // registration
            SsfStreamConfiguration other = transmitter.streamManagementService()
                .createStream("other", push("CaepSessionRevoked"));
            SsfStreamConfiguration reviewed = transmitter.streamManagementService()
                .createStream("reviewed", push("CaepSessionRevoked"));
            SsfStreamConfiguration closed = transmitter.streamManagementService()
                .createStream("closed", push("CaepSessionRevoked"));
            assertThat(transmitter.streamReaderService().getStatus("other", other.streamId()).status())
                .isEqualTo(SsfStreamStatus.ENABLED);
            assertThat(transmitter.streamReaderService().getStatus("reviewed", reviewed.streamId()).status())
                .isEqualTo(SsfStreamStatus.PAUSED);
            assertThat(transmitter.streamReaderService().getStatus("closed", closed.streamId()).status())
                .isEqualTo(SsfStreamStatus.DISABLED);

            // SSF 1.0, section 8.1.2: a paused stream keeps what is published, a disabled
            // one does not
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), user);
            assertThat(pushes.pushes).hasSize(1);
            transmitter.streamAdministrationService()
                .updateStatus(reviewed.streamId(), SsfStreamStatus.ENABLED, "reviewed");
            // what was held, and the event that tells of the status
            assertThat(pushes.pushes).hasSize(3);
            // the status is the receiver's to change, as for any stream
            transmitter.streamManagementService()
                .updateStatus("closed", closed.streamId(), SsfStreamStatus.ENABLED, null);
            assertThat(pushes.pushes).hasSize(3);
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), user);
            assertThat(pushes.pushes).hasSize(6);
        }
    }

    // ---- a verification event for a stream that was just created

    @SuppressWarnings("unchecked")
    private static Map<String, Object> verificationOf(String encodedSet) throws Exception {
        com.nimbusds.jwt.JWTClaimsSet claims = com.nimbusds.jwt.SignedJWT.parse(encodedSet).getJWTClaimsSet();
        return (Map<String, Object>) claims.getJSONObjectClaim("events")
            .get(org.easyssf.core.event.SsfEventTypes.SSF_STREAM_VERIFICATION);
    }

    @Test
    void newStreamGetsNoVerificationEventUnlessTheTransmitterSendsOne() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER).streamPerDeliveryMethod(true));
        transmitter.streamManagementService().createStream("acme", push("CaepSessionRevoked"));
        SsfStreamConfiguration polled = transmitter.streamManagementService()
            .createStream("acme", poll("CaepCredentialChange"));
        this.clock.advance(Duration.ofMinutes(1));
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null),
                SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com")));
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(sets(transmitter, polled)).isEmpty();
    }

    @Test
    void newStreamGetsAVerificationEventWithoutStateOnceItsReceiverHasTheAnswer() throws Exception {
        SsfTransmitter transmitter = transmitter(
                SsfTransmitterSettings.builder(ISSUER).streamPerDeliveryMethod(true).verifyStreamAfterCreation(true));
        SsfStreamConfiguration pushed = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        SsfStreamConfiguration polled = transmitter.streamManagementService()
            .createStream("acme", poll("CaepCredentialChange"));
        SsfSubject user = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

        // a receiver that polls has it from the start: it polls when it knows its stream
        Map<String, String> sets = sets(transmitter, polled);
        assertThat(sets).hasSize(1);
        assertThat(verificationOf(sets.values().iterator().next())).doesNotContainKey("state");

        // a pushed one is not due before the delay has passed, a second and a half. It
        // does not hold back an event that comes meanwhile
        assertThat(this.pusher.pushes).isEmpty();
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), user);
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(verificationOf(this.pusher.pushes.get(0).encodedSet())).isNull();
        this.clock.advance(Duration.ofSeconds(2));
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), user);
        assertThat(this.pusher.pushes).hasSize(3);
        // about the stream (SSF 1.0, section 8.1.4.1), and before what was queued after
        // it
        String verification = this.pusher.pushes.get(1).encodedSet();
        assertThat(verificationOf(verification)).isNotNull().doesNotContainKey("state");
        assertThat(com.nimbusds.jwt.SignedJWT.parse(verification).getJWTClaimsSet().getJSONObjectClaim("sub_id"))
            .containsEntry("format", "opaque")
            .containsEntry("id", pushed.streamId());

        // nobody asked for it: the receiver may ask for one right away
        transmitter.streamManagementService().requestVerification("acme", pushed.streamId(), "abc");
        assertThat(this.pusher.pushes).hasSize(4);
        assertThat(verificationOf(this.pusher.pushes.get(3).encodedSet())).containsEntry("state", "abc");
    }

    @Test
    void registrationOfAReceiverSaysWhetherItsNewStreamIsVerified() {
        InMemorySsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER, SsfReceiverRegistration.builder("apple").verifyStreamAfterCreation(true).build());
        registrations.save(ISSUER, SsfReceiverRegistration.builder("quiet").verifyStreamAfterCreation(false).build());
        for (boolean ofTransmitter : List.of(false, true)) {
            RecordingSetPusher pushes = new RecordingSetPusher();
            try (SsfTransmitter transmitter = SsfTransmitter
                .builder(SsfTransmitterSettings.builder(ISSUER)
                    .verifyStreamAfterCreation(ofTransmitter)
                    .verifyStreamAfterCreationDelay(Duration.ZERO)
                    .build(), signer)
                .receiverRegistrationStore(registrations)
                .pusher(pushes)
                .pushExecutor(Runnable::run)
                .build()) {
                transmitter.streamManagementService().createStream("apple", push("CaepSessionRevoked"));
                assertThat(pushes.pushes).hasSize(1);
                transmitter.streamManagementService().createStream("quiet", push("CaepSessionRevoked"));
                assertThat(pushes.pushes).hasSize(1);
                // a receiver without a say gets what the transmitter does for all
                transmitter.streamManagementService().createStream("other", push("CaepSessionRevoked"));
                assertThat(pushes.pushes).hasSize(ofTransmitter ? 2 : 1);
            }
        }
    }

    @Test
    void verificationEventOfANewStreamIsPushedWhenItsDelayHasPassedWithoutAnythingElseHappening() throws Exception {
        RecordingSetPusher pushes = new RecordingSetPusher();
        // the clock of the system: the drainer is woken by a timer
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER)
                .verifyStreamAfterCreation(true)
                .verifyStreamAfterCreationDelay(Duration.ofMillis(200))
                .build(), signer)
            .pusher(pushes)
            .build()) {
            long created = System.nanoTime();
            transmitter.streamManagementService().createStream("acme", push("CaepSessionRevoked"));
            assertThat(pushes.pushes).isEmpty();
            long deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
            while (pushes.pushes.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertThat(pushes.pushes).hasSize(1);
            assertThat(Duration.ofNanos(System.nanoTime() - created)).isGreaterThanOrEqualTo(Duration.ofMillis(200));
        }
    }

    // ---- streams whose receiver went quiet

    private SsfTransmitterSettings.Builder quietAfterAnHour() {
        // the transmitter looks by itself once a minute, which no test waits for
        return SsfTransmitterSettings.builder(ISSUER).inactivityTimeout(Duration.ofHours(1));
    }

    @Test
    void streamOfAReceiverThatIsSeenInTimeStaysAsItIs() {
        SsfTransmitter transmitter = transmitter(quietAfterAnHour());
        SsfStreamConfiguration polled = transmitter.streamManagementService()
            .createStream("acme", poll("CaepSessionRevoked"));
        SsfStreamConfiguration pushed = transmitter.streamManagementService()
            .createStream("globex", push("CaepSessionRevoked"));
        // what the receiver may count on is in the configuration of its stream
        assertThat(polled.inactivityTimeout()).isEqualTo(Duration.ofHours(1));

        for (int i = 0; i < 4; i++) {
            this.clock.advance(Duration.ofMinutes(50));
            // a poll is activity of a polled stream, a call that names it of any
            sets(transmitter, polled);
            transmitter.streamReaderService().getStatus("globex", pushed.streamId());
            assertThat(transmitter.streamAdministrationService().expireInactiveStreams()).isEmpty();
        }
        assertThat(transmitter.streamReaderService().getStatus("acme", polled.streamId()).status())
            .isEqualTo(SsfStreamStatus.ENABLED);
        assertThat(this.pusher.pushes).isEmpty();
    }

    @Test
    void streamIsNeverExpiredWithoutATimeout() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER));
        SsfStreamConfiguration stream = transmitter.streamManagementService()
            .createStream("acme", poll("CaepSessionRevoked"));
        assertThat(stream.inactivityTimeout()).isNull();
        this.clock.advance(Duration.ofDays(365));
        assertThat(transmitter.streamAdministrationService().expireInactiveStreams()).isEmpty();
        assertThat(transmitter.streamReaderService().getStreams("acme")).hasSize(1);
    }

    @Test
    void streamOfAReceiverThatWentQuietIsPausedAndToldSo() throws Exception {
        SsfTransmitter transmitter = transmitter(quietAfterAnHour());
        SsfStreamConfiguration quiet = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        SsfStreamConfiguration lively = transmitter.streamManagementService()
            .createStream("globex", poll("CaepSessionRevoked"));
        this.clock.advance(Duration.ofMinutes(59));
        sets(transmitter, "globex", lively);
        assertThat(transmitter.streamAdministrationService().expireInactiveStreams()).isEmpty();

        this.clock.advance(Duration.ofMinutes(1));
        assertThat(transmitter.streamAdministrationService().expireInactiveStreams())
            .extracting((stream) -> stream.receiver())
            .containsExactly("acme");
        SsfStreamStatus status = transmitter.streamAdministrationService()
            .findEventStream(quiet.streamId())
            .orElseThrow()
            .status();
        assertThat(status.status()).isEqualTo(SsfStreamStatus.PAUSED);
        assertThat(status.reason()).contains("3600 seconds");
        // SSF 1.0, section 8.1.1: a stream that is paused for it gets a stream updated
        // event
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(com.nimbusds.jwt.SignedJWT.parse(this.pusher.pushes.get(0).encodedSet())
            .getJWTClaimsSet()
            .getJSONObjectClaim("events")).containsKey(org.easyssf.core.event.SsfEventTypes.SSF_STREAM_UPDATED);

        // once: a stream that is paused already is left alone
        this.clock.advance(Duration.ofHours(5));
        sets(transmitter, "globex", lively);
        assertThat(transmitter.streamAdministrationService().expireInactiveStreams()).isEmpty();
        assertThat(this.pusher.pushes).hasSize(1);

        // the receiver comes back and enables its stream, which counts as being seen
        transmitter.streamManagementService().updateStatus("acme", quiet.streamId(), SsfStreamStatus.ENABLED, null);
        assertThat(transmitter.streamAdministrationService().expireInactiveStreams()).isEmpty();
        assertThat(transmitter.streamReaderService().getStatus("acme", quiet.streamId()).status())
            .isEqualTo(SsfStreamStatus.ENABLED);
    }

    @Test
    void quietStreamIsDisabledOrDeletedWhenTheSettingsSaySo() {
        SsfTransmitter disabling = transmitter(
                quietAfterAnHour().inactivityAction(SsfTransmitterSettings.InactivityAction.DISABLE));
        SsfStreamConfiguration stream = disabling.streamManagementService()
            .createStream("acme", poll("CaepSessionRevoked"));
        this.clock.advance(Duration.ofHours(2));
        assertThat(disabling.streamAdministrationService().expireInactiveStreams()).hasSize(1);
        assertThat(
                disabling.streamAdministrationService().findEventStream(stream.streamId()).orElseThrow().isDisabled())
            .isTrue();
        disabling.close();

        SsfTransmitter deleting = transmitter(
                quietAfterAnHour().inactivityAction(SsfTransmitterSettings.InactivityAction.DELETE));
        deleting.streamManagementService().createStream("acme", poll("CaepSessionRevoked"));
        this.clock.advance(Duration.ofHours(2));
        assertThat(deleting.streamAdministrationService().expireInactiveStreams()).hasSize(1);
        assertThat(deleting.streamAdministrationService().getEventStreams()).isEmpty();
    }

    @Test
    void receiverThatPollsOftenIsNotedNowAndThen() {
        java.util.concurrent.atomic.AtomicInteger noted = new java.util.concurrent.atomic.AtomicInteger();
        org.easyssf.transmitter.stream.InMemorySsfStreamStore streams = new org.easyssf.transmitter.stream.InMemorySsfStreamStore() {
            @Override
            public void touch(String issuer, String streamId, java.time.Instant at) {
                noted.incrementAndGet();
                super.touch(issuer, streamId, at);
            }
        };
        this.transmitter = SsfTransmitter.builder(quietAfterAnHour().build(), signer)
            .streamStore(streams)
            .clock(this.clock)
            .build();
        SsfStreamConfiguration stream = this.transmitter.streamManagementService()
            .createStream("acme", poll("CaepSessionRevoked"));
        // a poll a second for half an hour: written every tenth of the timeout
        for (int second = 0; second < 1800; second++) {
            this.clock.advance(Duration.ofSeconds(1));
            sets(this.transmitter, stream);
        }
        assertThat(noted.get()).isEqualTo(5);
    }

    // ---- how many streams a receiver may have

    @Test
    void receiverHasOneStreamUnlessTheTransmitterAllowsOnePerDeliveryMethod() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER));
        transmitter.streamManagementService().createStream("acme", push("CaepSessionRevoked"));
        assertRefused(Reason.CONFLICT,
                () -> transmitter.streamManagementService().createStream("acme", poll("CaepCredentialChange")));
    }

    @Test
    void secondStreamOfTheSameDeliveryMethodIsRefused() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER).streamPerDeliveryMethod(true));
        transmitter.streamManagementService().createStream("acme", poll("CaepSessionRevoked"));
        assertRefused(Reason.CONFLICT,
                () -> transmitter.streamManagementService().createStream("acme", poll("CaepCredentialChange")));
        // and of another receiver it is its first
        assertThatNoException()
            .isThrownBy(() -> transmitter.streamManagementService().createStream("globex", poll("CaepSessionRevoked")));
    }

    @Test
    void secondStreamThatDeliversAnEventTypeOfTheFirstIsRefused() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER).streamPerDeliveryMethod(true));
        transmitter.streamManagementService().createStream("acme", push("CaepSessionRevoked", "CaepCredentialChange"));
        assertThatExceptionOfType(SsfTransmitterException.class)
            .isThrownBy(() -> transmitter.streamManagementService()
                .createStream("acme", poll("CaepCredentialChange", "CaepDeviceComplianceChange")))
            .satisfies((ex) -> {
                assertThat(ex.getReason()).isEqualTo(Reason.CONFLICT);
                assertThat(ex.getMessage()).contains("credential-change").doesNotContain("device-compliance-change");
            });
        assertThat(transmitter.streamReaderService().getStreams("acme")).hasSize(1);
    }

    @Test
    void pushedAndPolledStreamEachGetTheirEventTypes() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER).streamPerDeliveryMethod(true));
        // what has to arrive at once is pushed, the rest is fetched
        SsfStreamConfiguration pushed = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        SsfStreamConfiguration polled = transmitter.streamManagementService()
            .createStream("acme", poll("CaepDeviceComplianceChange"));
        assertThat(transmitter.streamReaderService().getStreams("acme")).hasSize(2);

        // one SET for the event, to the stream that delivers its type
        assertThat(transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER)).hasSize(1);
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(sets(transmitter, polled)).isEmpty();

        assertThat(transmitter.publish(SsfCaepEvent.of("CaepDeviceComplianceChange", null), USER)).hasSize(1);
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(sets(transmitter, polled)).hasSize(1);

        // each is verified and deleted by itself
        transmitter.streamManagementService().requestVerification("acme", pushed.streamId(), "p");
        transmitter.streamManagementService().requestVerification("acme", polled.streamId(), "q");
        assertThat(this.pusher.pushes).hasSize(2);
        assertThat(sets(transmitter, polled)).hasSize(2);
        transmitter.streamManagementService().deleteStream("acme", pushed.streamId());
        assertThat(transmitter.streamReaderService().getStreams("acme")).extracting(SsfStreamConfiguration::streamId)
            .containsExactly(polled.streamId());
    }

    @Test
    void streamIsNotChangedIntoTheDeliveryMethodOfTheOther() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER).streamPerDeliveryMethod(true));
        transmitter.streamManagementService().createStream("acme", push("CaepSessionRevoked"));
        SsfStreamConfiguration polled = transmitter.streamManagementService()
            .createStream("acme", poll("CaepDeviceComplianceChange"));
        assertRefused(Reason.CONFLICT,
                () -> transmitter.streamManagementService()
                    .updateStream("acme", polled.streamId(),
                            SsfStreamRequest.builder().delivery(SsfStreamDelivery.push(ENDPOINT)).build()));
    }

    @Test
    void eventTypeMovesToTheStreamThatAsksForItWithoutAnEventBeingMissedOrDoubled() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER).streamPerDeliveryMethod(true));
        SsfStreamConfiguration pushed = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        SsfStreamConfiguration polled = transmitter.streamManagementService()
            .createStream("acme", poll("CaepDeviceComplianceChange", "CaepCredentialChange"));
        transmitter.publish(SsfCaepEvent.of("CaepCredentialChange", null), USER);
        assertThat(sets(transmitter, polled)).hasSize(1);

        // the receiver wants credential changes at once from now on: one request
        SsfStreamConfiguration changed = transmitter.streamManagementService()
            .updateStream("acme", pushed.streamId(),
                    SsfStreamRequest.builder().eventsRequested("CaepSessionRevoked", "CaepCredentialChange").build());
        assertThat(changed.eventsDelivered()).containsExactlyInAnyOrder(
                org.easyssf.core.event.SsfEventTypes.CAEP_SESSION_REVOKED,
                org.easyssf.core.event.SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        SsfStreamConfiguration other = transmitter.streamReaderService().getStream("acme", polled.streamId());
        assertThat(other.eventsDelivered())
            .containsExactly(org.easyssf.core.event.SsfEventTypes.CAEP_DEVICE_COMPLIANCE_CHANGE);
        // what it asked for is as it wrote it
        assertThat(other.eventsRequested()).hasSize(2);

        // the next one is pushed, once; the one that waited is still fetched
        assertThat(transmitter.publish(SsfCaepEvent.of("CaepCredentialChange", null), USER)).hasSize(1);
        assertThat(this.pusher.pushes).hasSize(1);
        assertThat(sets(transmitter, polled)).hasSize(1);
    }

    @Test
    void changingSomethingElseAboutAStreamTakesNoEventTypeBack() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER).streamPerDeliveryMethod(true));
        SsfStreamConfiguration pushed = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        SsfStreamConfiguration polled = transmitter.streamManagementService()
            .createStream("acme", poll("CaepCredentialChange"));
        transmitter.streamManagementService()
            .updateStream("acme", pushed.streamId(),
                    SsfStreamRequest.builder().eventsRequested("CaepSessionRevoked", "CaepCredentialChange").build());

        // the polled stream still asks for credential changes; a new description is no
        // request for them
        SsfStreamConfiguration described = transmitter.streamManagementService()
            .updateStream("acme", polled.streamId(), SsfStreamRequest.builder().description("nightly").build());
        assertThat(described.eventsDelivered()).isEmpty();
        assertThat(transmitter.streamReaderService().getStream("acme", pushed.streamId()).eventsDelivered()).hasSize(2);
    }

    @Test
    void eventTypeAStreamGivesUpOrLeavesBehindGoesToTheOtherThatAsksForIt() {
        SsfTransmitter transmitter = transmitter(SsfTransmitterSettings.builder(ISSUER).streamPerDeliveryMethod(true));
        SsfStreamConfiguration pushed = transmitter.streamManagementService()
            .createStream("acme", push("CaepSessionRevoked"));
        SsfStreamConfiguration polled = transmitter.streamManagementService()
            .createStream("acme", poll("CaepCredentialChange"));
        transmitter.streamManagementService()
            .updateStream("acme", pushed.streamId(),
                    SsfStreamRequest.builder().eventsRequested("CaepSessionRevoked", "CaepCredentialChange").build());

        // the pushed stream gives credential changes up: the polled one, which asks for
        // them, has them again, and no event falls between the two
        transmitter.streamManagementService()
            .updateStream("acme", pushed.streamId(),
                    SsfStreamRequest.builder().eventsRequested("CaepSessionRevoked").build());
        assertThat(transmitter.streamReaderService().getStream("acme", polled.streamId()).eventsDelivered())
            .containsExactly(org.easyssf.core.event.SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        transmitter.publish(SsfCaepEvent.of("CaepCredentialChange", null), USER);
        assertThat(this.pusher.pushes).isEmpty();
        assertThat(sets(transmitter, polled)).hasSize(1);

        // and when the pushed stream is deleted while it has them
        transmitter.streamManagementService()
            .updateStream("acme", pushed.streamId(),
                    SsfStreamRequest.builder().eventsRequested("CaepSessionRevoked", "CaepCredentialChange").build());
        assertThat(transmitter.streamReaderService().getStream("acme", polled.streamId()).eventsDelivered()).isEmpty();
        transmitter.streamManagementService().deleteStream("acme", pushed.streamId());
        assertThat(transmitter.streamReaderService().getStream("acme", polled.streamId()).eventsDelivered())
            .containsExactly(org.easyssf.core.event.SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> sets(SsfTransmitter transmitter, SsfStreamConfiguration stream) {
        return sets(transmitter, "acme", stream);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> sets(SsfTransmitter transmitter, String receiver,
            SsfStreamConfiguration stream) {
        return (Map<String, String>) transmitter.pollService().poll(receiver, stream.streamId(), Map.of()).get("sets");
    }

}
