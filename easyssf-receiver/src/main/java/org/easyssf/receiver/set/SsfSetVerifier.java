package org.easyssf.receiver.set;

import java.util.Collection;
import java.util.List;

import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;

/**
 * Verifies an encoded Security Event Token (RFC 8417).
 */
public interface SsfSetVerifier {

    /**
     * Verifies the signature and claims of the given SET.
     * @param encodedSet the SET in JWS compact serialization
     * @return the verified token
     * @throws SsfSetVerificationException if the SET is invalid
     * @throws SsfTransmitterUnavailableException if the transmitter's metadata or keys
     * cannot be obtained
     */
    SsfEventToken verify(String encodedSet);

    /**
     * Whether SETs of the given issuer are verified by this verifier, that is whether the
     * issuer is one of the transmitters of the receiver. The issuer of a SET that was
     * rejected is not verified: before it is used for something that is kept, a metric
     * tag for instance, it has to be a known one, or every caller of the push endpoint
     * could add a value of its own.
     * @param issuer the issuer, may be {@code null}
     * @return {@code false} by default, as for a verifier that does not tell
     */
    default boolean knowsIssuer(String issuer) {
        return false;
    }

    /**
     * This verifier with policies that are asked about every SET it has verified, in
     * their order: a SET one of them refuses is not returned. For a verifier that has no
     * way of its own to take policies, which {@link NimbusSsfSetVerifier#addPolicy} is.
     * @param policies what the receiver demands of a SET beyond what makes it valid
     * @return a verifier that verifies as this one and then asks the policies; this
     * verifier if there are none
     */
    default SsfSetVerifier withPolicies(Collection<? extends SsfSetPolicy> policies) {
        SsfAssert.notNull(policies, "policies must not be null");
        List<SsfSetPolicy> all = List.copyOf(policies);
        if (all.isEmpty()) {
            return this;
        }
        SsfSetVerifier verifier = this;
        return new SsfSetVerifier() {

            @Override
            public SsfEventToken verify(String encodedSet) {
                SsfEventToken eventToken = verifier.verify(encodedSet);
                for (SsfSetPolicy policy : all) {
                    policy.check(eventToken);
                }
                return eventToken;
            }

            @Override
            public boolean knowsIssuer(String issuer) {
                return verifier.knowsIssuer(issuer);
            }

        };
    }

}
