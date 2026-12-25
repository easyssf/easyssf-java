package org.easyssf.transmitter.metadata;

import java.net.URI;

import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;

/**
 * Makes the transmitter configuration metadata (SSF 1.0, section 7.1) a transmitter
 * publishes out of its settings, and says where its endpoints are. The transmitter itself
 * knows nothing of HTTP paths; an implementation belongs to whatever serves the
 * endpoints. It keeps no state of a transmitter and may be shared by several.
 */
public interface SsfTransmitterMetadataProvider {

    /**
     * @param settings the settings of the transmitter
     * @return its metadata: the issuer, the endpoints, and what the settings say of
     * delivery methods, authorization schemes and default subjects
     */
    SsfTransmitterMetadata getMetadata(SsfTransmitterSettings settings);

    /**
     * The poll endpoint (RFC 8936) of a stream, which is not part of the metadata: a
     * receiver learns it from the {@code delivery} of its stream (SSF 1.0, section
     * 6.1.2).
     * @param settings the settings of the transmitter the stream belongs to
     * @param streamId the identifier of the stream
     * @return where the receiver polls the stream, an https URL
     */
    URI getPollEndpoint(SsfTransmitterSettings settings, String streamId);

}
