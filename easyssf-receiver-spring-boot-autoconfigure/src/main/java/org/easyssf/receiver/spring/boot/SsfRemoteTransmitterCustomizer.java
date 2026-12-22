package org.easyssf.receiver.spring.boot;

import org.easyssf.receiver.transmitter.SsfRemoteTransmitter;

/**
 * Callback to customize a transmitter before it is built, for transmitters configured
 * under {@code easyssf.receiver.transmitters.<name>.*}, whose parts are not beans. Every
 * bean of this type is called for every transmitter, the default one included; the
 * {@link SsfRemoteTransmitter.Builder#name() name} tells which.
 */
@FunctionalInterface
public interface SsfRemoteTransmitterCustomizer {

    void customize(SsfRemoteTransmitter.Builder builder);

}
