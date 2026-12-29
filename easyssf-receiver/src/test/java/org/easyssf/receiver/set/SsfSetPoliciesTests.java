package org.easyssf.receiver.set;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.easyssf.core.http.JdkSsfHttpClient;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The policies of a configuration and of an application on the verifier a transmitter has
 * in the end, as an integration applies them.
 */
class SsfSetPoliciesTests {

    @Test
    void policyThatRefusesIsAskedAroundAVerifierOfAnotherKind() {
        SsfSetPolicy refusing = (eventToken) -> {
            throw new SsfSetVerificationException(SsfSetVerificationException.ACCESS_DENIED, "refused");
        };
        SsfSetVerifier other = (encodedSet) -> null;
        SsfSetVerifier applied = SsfSetPolicies.apply(other, List.of(refusing));
        assertThatExceptionOfType(SsfSetVerificationException.class).isThrownBy(() -> applied.verify("set"))
            .withMessageContaining("refused");
    }

    @Test
    void verifierThatAnotherOneIsPutAroundKeepsItsPolicies() {
        NimbusSsfSetVerifier made = nimbus();
        SsfSetMaxAgePolicy configured = SsfSetMaxAgePolicy.of(Duration.ofMinutes(5));
        made.addPolicy(configured);
        AtomicInteger asked = new AtomicInteger();
        SsfSetPolicy counting = (eventToken) -> asked.incrementAndGet();
        SsfSetVerifier around = (encodedSet) -> null;
        SsfSetVerifier applied = SsfSetPolicies.apply(around, List.of(counting));
        // the one that was wrapped may be used on its own as well, as a bean for instance
        assertThat(made.getPolicies()).containsExactly(configured);
        assertThat(applied).isNotSameAs(around);
        applied.verify("set");
        assertThat(asked).hasValue(1);
    }

    @Test
    void verifierOfTheLibraryIsNotGivenAnAgeLimitItHasASecondTime() {
        NimbusSsfSetVerifier made = nimbus();
        made.addPolicy(SsfSetMaxAgePolicy.builder()
            .maxAge(Duration.ofMinutes(5))
            .maxAgeOf("caep", Duration.ofMinutes(1))
            .build());
        SsfSetPolicy ofTheApplication = (eventToken) -> {
        };
        // the same limits, made of the same configuration once more
        SsfSetPolicy again = SsfSetMaxAgePolicy.builder()
            .maxAgeOf("CAEP", Duration.ofMinutes(1))
            .maxAge(Duration.ofMinutes(5))
            .build();
        SsfSetVerifier applied = SsfSetPolicies.apply(made, List.of(again, ofTheApplication, ofTheApplication));
        assertThat(applied).isSameAs(made);
        assertThat(made.getPolicies()).containsExactly(again, ofTheApplication);
    }

    @Test
    void verifierOfTheLibraryThatHasAnotherAgeLimitIsGivenTheOneOfTheConfigurationAsWell() {
        NimbusSsfSetVerifier ofTheApplication = nimbus();
        SsfSetMaxAgePolicy anHour = SsfSetMaxAgePolicy.of(Duration.ofHours(1));
        ofTheApplication.addPolicy(anHour);
        SsfSetMaxAgePolicy fiveMinutes = SsfSetMaxAgePolicy.of(Duration.ofMinutes(5));
        SsfSetPolicies.apply(ofTheApplication, List.of(fiveMinutes));
        assertThat(ofTheApplication.getPolicies()).containsExactly(anHour, fiveMinutes);
    }

    @Test
    void verifierIsLeftAsItIsWhenNothingIsDemanded() {
        SsfSetVerifier other = (encodedSet) -> null;
        assertThat(SsfSetPolicies.apply(other, List.of())).isSameAs(other);
    }

    private static NimbusSsfSetVerifier nimbus() {
        return new NimbusSsfSetVerifier("https://tx.example", () -> "https://tx.example/jwks", new JdkSsfHttpClient());
    }

}
