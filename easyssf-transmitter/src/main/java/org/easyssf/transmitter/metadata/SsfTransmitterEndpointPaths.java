package org.easyssf.transmitter.metadata;

/**
 * The paths of the endpoints of a transmitter below its issuer: what
 * {@code SsfTransmitterEndpoints} serves and what
 * {@link DefaultSsfTransmitterMetadataProvider} publishes in the metadata.
 */
public final class SsfTransmitterEndpointPaths {

    private SsfTransmitterEndpointPaths() {
    }

    /**
     * Where the JWK Set is published, below the issuer.
     */
    public static final String JWKS_PATH = "/jwks";

    /**
     * The configuration endpoint (SSF 1.0, section 8.1.1), below the issuer.
     */
    public static final String CONFIGURATION_PATH = "/streams";

    /**
     * The status endpoint (SSF 1.0, section 8.1.2), below the issuer.
     */
    public static final String STATUS_PATH = "/status";

    /**
     * The endpoint to add a subject (SSF 1.0, section 8.1.3.2), below the issuer.
     */
    public static final String ADD_SUBJECT_PATH = "/subjects:add";

    /**
     * The endpoint to remove a subject (SSF 1.0, section 8.1.3.3), below the issuer.
     */
    public static final String REMOVE_SUBJECT_PATH = "/subjects:remove";

    /**
     * The verification endpoint (SSF 1.0, section 8.1.4.2), below the issuer.
     */
    public static final String VERIFICATION_PATH = "/verify";

    /**
     * The poll endpoints (RFC 8936), below the issuer; the identifier of the stream
     * follows as a path segment.
     */
    public static final String POLL_PATH = "/poll";

}
