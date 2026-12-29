package org.easyssf.receiver.spring.boot.autoconfigure;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * An age limit for an event type that is set with an environment variable, which does not
 * keep the case of the alias.
 */
class SsfSetMaxAgeEnvironmentTests {

    @Test
    void ageLimitConfiguredViaEnvironmentIsEnforcedOrRejectedAtStartup() {
        try (var tx = new TestTransmitter()) {
            var old = tx.signSet(tx.setClaims("CaepSessionRevoked", SsfSubjectIdentifiers.opaque("s"))
                .issueTime(Date.from(Instant.now().minusSeconds(600)))
                .build());
            new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(SsfReceiverAutoConfiguration.class))
                .withPropertyValues("easyssf.receiver.transmitter-issuer=" + tx.issuer(),
                        "easyssf.receiver.expected-audience=" + TestTransmitter.AUDIENCE)
                .withInitializer(context -> context.getEnvironment()
                    .getPropertySources()
                    .addFirst(new SystemEnvironmentPropertySource("systemEnvironment",
                            Map.of("EASYSSF_RECEIVER_SETVALIDATION_EVENTMAXAGE_CAEPSESSIONREVOKED", "5m"))))
                .run(context -> {
                    if (context.getStartupFailure() != null) {
                        assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("event-max-age");
                        return;
                    }
                    var ages = context.getBean(SsfReceiverProperties.class).getSetValidation().getEventMaxAge();
                    assertThat(ages).containsValue(Duration.ofMinutes(5));
                    assertThatExceptionOfType(SsfSetVerificationException.class).as("Bound event ages %s", ages)
                        .isThrownBy(() -> context.getBean(SsfSetProcessor.class).process(old))
                        .withMessageContaining("CaepSessionRevoked");
                });
        }
    }

    @Test
    void eventActionFromTheEnvironmentOverridesTheDefaultForTheSameAlias() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(SsfReceiverAutoConfiguration.class))
            .withPropertyValues("easyssf.receiver.transmitter-issuer=https://tx.example",
                    "easyssf.receiver.expected-audience=receiver")
            .withInitializer(context -> context.getEnvironment()
                .getPropertySources()
                .addFirst(new SystemEnvironmentPropertySource("systemEnvironment",
                        Map.of("EASYSSF_RECEIVER_EVENTACTIONS_CAEPSESSIONREVOKED", "ignore"))))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(SsfReceiverProperties.class).resolvedEventActions())
                    .doesNotContainKey(SsfEventTypes.CAEP_SESSION_REVOKED);
            });
    }

    @Test
    void eventActionForANameThatIsNoEventTypeFailsTheStart() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(SsfReceiverAutoConfiguration.class))
            .withPropertyValues("easyssf.receiver.transmitter-issuer=https://tx.example",
                    "easyssf.receiver.expected-audience=receiver",
                    "easyssf.receiver.event-actions.CaepSessionRevokd=ignore")
            .run(context -> assertThat(context).hasFailed()
                .getFailure()
                .rootCause()
                .hasMessageContaining("easyssf.receiver.event-actions.CaepSessionRevokd"));
    }

}
