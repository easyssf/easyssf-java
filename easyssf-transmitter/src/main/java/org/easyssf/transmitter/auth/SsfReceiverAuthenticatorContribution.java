package org.easyssf.transmitter.auth;

/**
 * Adds a way to know receivers to the {@link SsfReceiverAuthenticator} an integration
 * puts together, next to the receivers with a fixed token: every contribution is asked,
 * in their order, until one knows the receiver. The Spring Boot starter takes the beans
 * of this type and contributes the clients of the authorization server the application
 * is, and the clients of other authorization servers that are receivers; an application
 * adds its own.
 *
 * <p>
 * What is contributed belongs to the one transmitter of the application, as the receivers
 * of its configuration do. An application with several transmitters declares the
 * {@link SsfReceiverAuthenticator} itself.
 */
@FunctionalInterface
public interface SsfReceiverAuthenticatorContribution {

    SsfReceiverAuthenticator authenticator();

}
