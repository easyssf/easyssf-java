package org.easyssf.receiver.transmitter;

/**
 * Provides the access token the receiver authenticates with when it calls the stream
 * management and poll endpoints of the transmitter. Implement it to obtain the token in
 * another way than the built-in ones.
 */
@FunctionalInterface
public interface SsfTransmitterTokenProvider {

    /**
     * @return the access token to send as bearer token, or {@code null} to call the
     * transmitter without authentication
     */
    String getAccessToken();

    /**
     * Called when the transmitter rejected the access token (HTTP 401), so that the next
     * call of {@link #getAccessToken()} returns a new one. Does nothing by default.
     */
    default void invalidate() {
    }

    /**
     * What a provider that failed has to say in a message that is logged or shown, the
     * last error of a poll in the health of an application for instance: the message of
     * the exception if the provider is the one of easyssf,
     * {@link ClientCredentialsSsfTransmitterTokenProvider} itself and no subclass, whose
     * messages name the token endpoint without what may be a secret; the type of the
     * exception for any other provider, whatever the type and wherever the provider is
     * from. What an application or an integration writes into an exception are its words,
     * and may quote the URL it called.
     * @param provider the provider that failed
     * @param failure what it threw
     * @return the message or the name of the type
     */
    static String reasonOf(SsfTransmitterTokenProvider provider, RuntimeException failure) {
        boolean builtIn = provider != null && provider.getClass() == ClientCredentialsSsfTransmitterTokenProvider.class;
        return (builtIn && failure.getMessage() != null) ? failure.getMessage() : failure.getClass().getName();
    }

}
