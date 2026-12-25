package org.easyssf.transmitter.metadata;

import java.util.Map;

import org.easyssf.core.SsfProfile;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;

/**
 * Makes the transmitter metadata of the legacy profile, {@link SsfProfile#SSE_CAEP},
 * which a transmitter that speaks it publishes at {@value #WELL_KNOWN_PATH} followed by
 * the path of its issuer, next to the metadata of SSF 1.0 that the
 * {@link SsfTransmitterMetadataProvider} makes. Stateless like that one: the settings of
 * the transmitter are an argument.
 */
public interface SseTransmitterMetadataProvider {

    /**
     * Where the legacy metadata is published, before the path of the issuer.
     */
    String WELL_KNOWN_PATH = "/.well-known/sse-configuration";

    /**
     * @param settings the settings of the transmitter
     * @return the members of the legacy metadata document
     */
    Map<String, Object> getMetadata(SsfTransmitterSettings settings);

}
