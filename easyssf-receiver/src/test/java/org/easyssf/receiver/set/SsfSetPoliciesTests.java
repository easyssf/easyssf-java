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

    private final AtomicInteger asked = new AtomicInteger();

    private final SsfSetPolicy counting = (eventToken) -> this.asked.incrementAndGet();

    @Test
    void policyThatRefusesIsAskedAroundAVerifierOfAnotherKind() {
        SsfSetPolicy refusing = (eventToken) -> {
            throw new SsfSetVerificationException(SsfSetVerificationException.ACCESS_DENIED, "refused");
        };
        SsfSetVerifier other = (encodedSet) -> null;
        SsfSetVerifier applied = SsfSetPolicies.apply(other, null, SsfSetPolicies.configured(refusing), List.of());
        assertThatExceptionOfType(SsfSetVerificationException.class).isThrownBy(() -> applied.verify("set"))
            .withMessageContaining("refused");
    }

    @Test
    void policyOfTheConfigurationIsNotAskedTwiceWhenAnotherVerifierPassesOnToTheOneThatHasIt() {
        NimbusSsfSetVerifier made = nimbus();
        SsfSetPolicy configured = SsfSetPolicies.configured(this.counting);
        made.addPolicy(configured);
        AtomicInteger askedOfItsOwn = new AtomicInteger();
        SsfSetPolicy own = (eventToken) -> askedOfItsOwn.incrementAndGet();
        made.addPolicy(own);
        // a verifier of the application that passes on to the one the integration made
        SsfSetVerifier around = (encodedSet) -> {
            made.getPolicies().forEach((policy) -> policy.check(null));
            return null;
        };
        SsfSetVerifier applied = SsfSetPolicies.apply(around, made, SsfSetPolicies.configured(this.counting),
                List.of());
        // the policy the application gave the verifier itself stays where it is
        assertThat(made.getPolicies()).containsExactly(own);
        applied.verify("set");
        assertThat(this.asked).hasValue(1);
        assertThat(askedOfItsOwn).hasValue(1);
    }

    @Test
    void verifierOfTheLibraryTakesThePoliciesItselfAndEachOnce() {
        NimbusSsfSetVerifier made = nimbus();
        SsfSetPolicy configured = SsfSetPolicies.configured(this.counting);
        made.addPolicy(configured);
        SsfSetPolicy ofTheApplication = (eventToken) -> {
        };
        made.addPolicy(ofTheApplication);
        SsfSetPolicy another = (eventToken) -> {
        };
        SsfSetVerifier applied = SsfSetPolicies.apply(made, made, SsfSetPolicies.configured(this.counting),
                List.of(ofTheApplication, another));
        assertThat(applied).isSameAs(made);
        assertThat(made.getPolicies()).containsExactly(configured, ofTheApplication, another);
    }

    @Test
    void verifierOfTheLibraryThatHasNoPolicyOfTheConfigurationIsGivenIt() {
        NimbusSsfSetVerifier ofTheApplication = nimbus();
        SsfSetPolicy own = SsfSetMaxAgePolicy.of(Duration.ofHours(1));
        ofTheApplication.addPolicy(own);
        // not marked: apply marks it, so that a second call does not add it again
        SsfSetPolicies.apply(ofTheApplication, nimbus(), this.counting, List.of());
        SsfSetPolicies.apply(ofTheApplication, null, this.counting, List.of());
        assertThat(ofTheApplication.getPolicies()).hasSize(2).first().isSameAs(own);
        assertThat(SsfSetPolicies.isConfigured(ofTheApplication.getPolicies().get(1))).isTrue();
        assertThat(SsfSetPolicies.isConfigured(own)).isFalse();
    }

    @Test
    void verifierIsLeftAsItIsWhenNothingIsDemanded() {
        SsfSetVerifier other = (encodedSet) -> null;
        assertThat(SsfSetPolicies.apply(other, null, null, List.of())).isSameAs(other);
    }

    private static NimbusSsfSetVerifier nimbus() {
        return new NimbusSsfSetVerifier("https://tx.example", () -> "https://tx.example/jwks", new JdkSsfHttpClient());
    }

}
