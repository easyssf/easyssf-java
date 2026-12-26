package org.easyssf.transmitter.metadata;

import java.net.URI;

import org.easyssf.core.SsfVersion;
import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;

/**
 * The metadata of a transmitter whose endpoints are at the
 * {@link SsfTransmitterEndpointPaths default paths} below its issuer.
 */
public class DefaultSsfTransmitterMetadataProvider implements SsfTransmitterMetadataProvider {

    @Override
    public URI getPollEndpoint(SsfTransmitterSettings settings, String streamId) {
        SsfAssert.hasText(streamId, "streamId must not be empty");
        return URI.create(settings.issuer() + SsfTransmitterEndpointPaths.POLL_PATH + "/" + streamId);
    }

    @Override
    public SsfTransmitterMetadata getMetadata(SsfTransmitterSettings settings) {
        String issuer = settings.issuer();
        return SsfTransmitterMetadata.builder(issuer)
            .specVersion(SsfVersion.SSF_1_0)
            .jwksUri(URI.create(issuer + SsfTransmitterEndpointPaths.JWKS_PATH))
            .deliveryMethodsSupported(settings.deliveryMethods())
            .configurationEndpoint(URI.create(issuer + SsfTransmitterEndpointPaths.CONFIGURATION_PATH))
            .statusEndpoint(URI.create(issuer + SsfTransmitterEndpointPaths.STATUS_PATH))
            .addSubjectEndpoint(URI.create(issuer + SsfTransmitterEndpointPaths.ADD_SUBJECT_PATH))
            .removeSubjectEndpoint(URI.create(issuer + SsfTransmitterEndpointPaths.REMOVE_SUBJECT_PATH))
            .verificationEndpoint(URI.create(issuer + SsfTransmitterEndpointPaths.VERIFICATION_PATH))
            .authorizationSchemes(settings.authorizationSchemes())
            .defaultSubjects(settings.defaultSubjects())
            .build();
    }

}
