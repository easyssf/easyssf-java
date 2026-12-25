package org.easyssf.transmitter.spring.boot;

import org.easyssf.transmitter.SsfTransmitter;

/**
 * Callback to customize the transmitter of the application before it is built: what the
 * properties and the beans of its parts do not reach, a listener for verification
 * requests or an executor for the pushes for example.
 */
@FunctionalInterface
public interface SsfTransmitterCustomizer {

    void customize(SsfTransmitter.Builder builder);

}
