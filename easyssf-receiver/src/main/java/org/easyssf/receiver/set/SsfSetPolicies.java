package org.easyssf.receiver.set;

import java.util.Collection;
import java.util.List;

import org.easyssf.core.support.SsfAssert;

/**
 * Gives a verifier the policies of a receiver, for an integration that makes a verifier
 * of its configuration and lets the application change or replace it afterwards: the
 * Spring Boot starter with its customizers, the Quarkus extension with its producers.
 * What the configuration demands of a SET then holds for the verifier a transmitter has
 * in the end, whoever made it.
 */
public final class SsfSetPolicies {

    private SsfSetPolicies() {
    }

    /**
     * The verifier a transmitter is to have, with the policies of the receiver: what its
     * configuration demands, the maximum age its properties say for instance, and the
     * policies of the application.
     * <p>
     * A {@link NimbusSsfSetVerifier} takes the policies itself and is returned. It is
     * given each policy it does not have yet, by {@code equals}: the verifier an
     * integration made of its configuration has the policy of that configuration already,
     * and is not given it a second time if the policy is equal to the one it was made
     * with, as two {@link SsfSetMaxAgePolicy} with the same limits are. A policy that
     * demands something else is added, whoever put the other one there.
     * <p>
     * Any other verifier, one of the application that wraps the verifier of the
     * integration for instance, is given the policies around it with
     * {@link SsfSetVerifier#withPolicies}. No verifier loses a policy by this: one that
     * is wrapped keeps what it demands, as it may be used on its own as well, so a SET
     * that passes through both is asked about twice, with the same answer.
     * @param verifier the verifier the transmitter ends up with, after the application
     * had its say
     * @param policies the policies of the receiver in their order, those of the
     * configuration first
     * @return the verifier to use: the given one, or one around it
     */
    public static SsfSetVerifier apply(SsfSetVerifier verifier, Collection<? extends SsfSetPolicy> policies) {
        SsfAssert.notNull(verifier, "verifier must not be null");
        SsfAssert.notNull(policies, "policies must not be null");
        if (verifier instanceof NimbusSsfSetVerifier nimbus) {
            for (SsfSetPolicy policy : policies) {
                List<SsfSetPolicy> there = nimbus.getPolicies();
                if (!there.contains(policy)) {
                    nimbus.addPolicy(policy);
                }
            }
            return nimbus;
        }
        return verifier.withPolicies(policies);
    }

}
