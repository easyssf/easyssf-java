package org.easyssf.receiver.spring.boot.autoconfigure;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;

import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetMaxAgePolicy;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.receiver.set.SsfSetVerifier;
import org.easyssf.receiver.spring.boot.SsfTransmitterCustomizer;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The age policy the starter makes of the properties next to age policies the application
 * has for itself: the starter moves and counts its own, and leaves the others alone.
 */
class SsfSetPolicyCompositionTests {

    @Test
    void unrelatedAgePolicyOnApplicationVerifierDoesNotReplaceConfiguredLimit() {
        try (var tx = new TestTransmitter()) {
            var nimbus = new NimbusSsfSetVerifier(tx.issuer(), tx::jwksUri, new JdkSsfHttpClient());
            nimbus.setExpectedAudience(TestTransmitter.AUDIENCE);
            nimbus.addPolicy(SsfSetMaxAgePolicy.builder().maxAge("CaepCredentialChange", Duration.ofHours(1)).build());
            var old = oldSessionEvent(tx);
            runner(tx).withBean(SsfSetVerifier.class, () -> nimbus)
                .withPropertyValues("easyssf.receiver.set-validation.max-age=5m")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThatExceptionOfType(SsfSetVerificationException.class)
                        .isThrownBy(() -> context.getBean(SsfSetProcessor.class).process(old))
                        .withMessageContaining("CaepSessionRevoked");
                });
        }
    }

    @Test
    void decoratingANimbusVerifierPreservesTheApplicationsOwnAgePolicy() {
        try (var tx = new TestTransmitter()) {
            var old = oldSessionEvent(tx);
            runner(tx).withBean(SsfTransmitterCustomizer.class, () -> builder -> {
                var verifier = (NimbusSsfSetVerifier) builder.verifier();
                verifier.addPolicy(SsfSetMaxAgePolicy.of(Duration.ofMinutes(5)));
                builder.verifier(verifier::verify);
            }).run(context -> {
                assertThat(context).hasNotFailed();
                assertThatExceptionOfType(SsfSetVerificationException.class)
                    .isThrownBy(() -> context.getBean(SsfSetProcessor.class).process(old))
                    .withMessageContaining("CaepSessionRevoked");
            });
        }
    }

    private ApplicationContextRunner runner(TestTransmitter tx) {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SsfReceiverAutoConfiguration.class))
            .withPropertyValues("easyssf.receiver.transmitter-issuer=" + tx.issuer(),
                    "easyssf.receiver.expected-audience=" + TestTransmitter.AUDIENCE);
    }

    private String oldSessionEvent(TestTransmitter tx) {
        return tx.signSet(tx.setClaims("CaepSessionRevoked", SsfSubjectIdentifiers.opaque("s"))
            .issueTime(Date.from(Instant.now().minusSeconds(600)))
            .build());
    }
}
