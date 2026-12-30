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
     * The endpoint to add a subject (SSF 1.0, section 8.1.3.2), below the issuer. The
     * specification does not say where it is: a receiver has it from the metadata
     * ({@code add_subject_endpoint}, section 7.1). Its examples have a colon in the path
     * ({@code /subjects:add}), which this one has not: some HTTP clients and proxies send
     * a colon percent-encoded, and a path without one is the same for all of them.
     */
    public static final String ADD_SUBJECT_PATH = "/subjects/add";

    /**
     * The endpoint to remove a subject (SSF 1.0, section 8.1.3.3), below the issuer, see
     * {@link #ADD_SUBJECT_PATH}.
     */
    public static final String REMOVE_SUBJECT_PATH = "/subjects/remove";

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
