package org.easyssf.transmitter.spring.boot;

import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;

/**
 * Adds a way to know receivers to the {@link SsfReceiverAuthenticator} the starter puts
 * together, next to the receivers with a fixed token: every bean of this type is asked,
 * in the order of the beans, until one knows the receiver. The starter contributes the
 * clients of the authorization server the application is, and the clients of other
 * authorization servers that are receivers; an application adds its own.
 *
 * <p>
 * What is contributed belongs to the one transmitter of the application, as the receivers
 * of the properties do. An application with several transmitters declares the
 * {@link SsfReceiverAuthenticator} itself.
 */
@FunctionalInterface
public interface SsfReceiverAuthenticatorContribution {

    SsfReceiverAuthenticator authenticator();

}
