package org.easyssf.transmitter.metadata;

import java.net.URI;

import org.easyssf.core.metadata.SsfTransmitterMetadata;

/**
 * Provides the transmitter configuration metadata (SSF 1.0, section 7.1) a transmitter
 * publishes and acts by: its issuer, where its endpoints are, the delivery methods it
 * offers and which subjects a stream gets by default. The transmitter itself knows
 * nothing of HTTP paths; an implementation belongs to whatever serves the endpoints.
 */
public interface SsfTransmitterMetadataProvider {

    /**
     * A stream gets the events of all subjects ({@code default_subjects}, SSF 1.0,
     * section 7.1).
     */
    String DEFAULT_SUBJECTS_ALL = "ALL";

    /**
     * A stream gets the events of the subjects that were added to it.
     */
    String DEFAULT_SUBJECTS_NONE = "NONE";

    /**
     * @return the metadata, with an {@code issuer}; read anew whenever it is needed, so
     * it may change while the transmitter runs
     */
    SsfTransmitterMetadata getMetadata();

    /**
     * The poll endpoint (RFC 8936) of a stream, which is not part of the metadata: a
     * receiver learns it from the {@code delivery} of its stream (SSF 1.0, section
     * 6.1.2).
     * @param streamId the identifier of the stream
     * @return where the receiver polls the stream, an https URL
     */
    URI getPollEndpoint(String streamId);

}
