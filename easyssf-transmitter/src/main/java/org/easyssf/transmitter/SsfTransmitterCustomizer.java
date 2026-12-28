package org.easyssf.transmitter;

/**
 * Callback to customize a transmitter an integration builds from its configuration,
 * before it is built: what the configuration and the parts the application declares do
 * not reach, a listener for verification requests or an executor for the pushes for
 * example. The Spring Boot starter asks every bean of this type.
 */
@FunctionalInterface
public interface SsfTransmitterCustomizer {

    void customize(SsfTransmitter.Builder builder);

}
