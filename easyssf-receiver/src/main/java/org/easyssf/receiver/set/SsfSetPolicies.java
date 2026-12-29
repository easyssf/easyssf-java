package org.easyssf.receiver.set;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.support.SsfAssert;

/**
 * Gives a verifier the policies of a receiver, for an integration that makes a verifier
 * of its configuration and lets the application change or replace it afterwards: the
 * Spring Boot starter with its customizers, the Quarkus extension with its producers.
 * What the configuration demands of a SET then holds for the verifier a transmitter has
 * in the end, whoever made it, and is asked once.
 */
public final class SsfSetPolicies {

    private SsfSetPolicies() {
    }

    /**
     * Marks a policy as the one the integration made of its configuration, the maximum
     * age its properties say for instance, so that {@link #apply} can tell it from a
     * policy of the same kind the application has for itself, which is left where it is.
     * @param policy the policy of the configuration
     * @return a policy that checks as the given one and {@link #isConfigured is known} as
     * the one of the configuration
     */
    public static SsfSetPolicy configured(SsfSetPolicy policy) {
        SsfAssert.notNull(policy, "policy must not be null");
        return (policy instanceof Configured) ? policy : new Configured(policy);
    }

    /**
     * Whether a policy is one {@link #configured} made, and not one of the application.
     */
    public static boolean isConfigured(SsfSetPolicy policy) {
        return policy instanceof Configured;
    }

    /**
     * The verifier a transmitter is to have, with the policy of the configuration and the
     * policies of the application after it, each once. A {@link NimbusSsfSetVerifier}
     * takes them itself and is returned; any other verifier, one of the application that
     * wraps the verifier of the integration for instance, is given them around it with
     * {@link SsfSetVerifier#withPolicies}. In that case the policy of the configuration
     * is taken from the verifier the integration made, which the new one may pass on to,
     * so that it is not asked a second time.
     * @param verifier the verifier the transmitter ends up with, after the application
     * had its say
     * @param made the verifier the integration made before that, may be the same and may
     * be {@code null}
     * @param configured the policy of the configuration, from {@link #configured}, or
     * {@code null} if the configuration demands nothing
     * @param ofTheApplication the policies of the application, in their order
     * @return the verifier to use: the given one, or one around it
     */
    public static SsfSetVerifier apply(SsfSetVerifier verifier, SsfSetVerifier made, SsfSetPolicy configured,
            Collection<? extends SsfSetPolicy> ofTheApplication) {
        SsfAssert.notNull(verifier, "verifier must not be null");
        SsfAssert.notNull(ofTheApplication, "ofTheApplication must not be null");
        SsfSetPolicy marked = (configured != null) ? configured(configured) : null;
        if (verifier instanceof NimbusSsfSetVerifier nimbus) {
            List<SsfSetPolicy> there = nimbus.getPolicies();
            // the verifier the integration made has it already
            if (marked != null && there.stream().noneMatch(SsfSetPolicies::isConfigured)) {
                nimbus.addPolicy(marked);
            }
            ofTheApplication.stream().filter((policy) -> !there.contains(policy)).forEach(nimbus::addPolicy);
            return nimbus;
        }
        if (made != verifier && made instanceof NimbusSsfSetVerifier replaced) {
            // another verifier is in the place of the one the integration made, which it
            // may pass on to or not: the policy of the configuration is asked around the
            // new one, so the one the integration made does not ask a second time
            replaced.getPolicies().stream().filter(SsfSetPolicies::isConfigured).forEach(replaced::removePolicy);
        }
        List<SsfSetPolicy> policies = new ArrayList<>();
        if (marked != null) {
            policies.add(marked);
        }
        policies.addAll(ofTheApplication);
        return verifier.withPolicies(policies);
    }

    /**
     * The policy of the configuration, as a type of its own: an integration moves and
     * counts the policy it made, and leaves the ones of the application alone.
     */
    private record Configured(SsfSetPolicy policy) implements SsfSetPolicy {

        @Override
        public void check(SsfEventToken eventToken) {
            this.policy.check(eventToken);
        }

    }

}
