package org.easyssf.receiver.transmitter;

/**
 * Provides the JWT the receiver authenticates with at the token endpoint as
 * {@code client_assertion} (RFC 7523, section 2.2), when the receiver does not sign it
 * itself: a token the platform issues for the workload, such as the projected service
 * account token of a Kubernetes pod, which the authorization server accepts through a
 * federation with the issuer of the platform. Implement it to obtain the assertion in
 * another way than from a file, for example from a metadata service or an agent of the
 * platform.
 *
 * @see FileSsfClientAssertionProvider
 * @see ClientCredentialsSsfTransmitterTokenProvider#withClientAssertion
 */
@FunctionalInterface
public interface SsfClientAssertionProvider {

    /**
     * Called for every token request, so an implementation that caches the assertion has
     * to mind its expiry.
     * @return the assertion, a JWT in compact serialization that is valid now
     * @throws RuntimeException if there is none; the token request then fails as if the
     * token endpoint were unavailable and is tried again
     */
    String getClientAssertion();

}
