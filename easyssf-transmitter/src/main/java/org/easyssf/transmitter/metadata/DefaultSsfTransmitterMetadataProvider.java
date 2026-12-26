package org.easyssf.transmitter.metadata;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;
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
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("spec_version", SsfVersion.SSF_1_0.value());
        claims.put("issuer", issuer);
        claims.put("jwks_uri", issuer + SsfTransmitterEndpointPaths.JWKS_PATH);
        claims.put("delivery_methods_supported",
                settings.deliveryMethods().stream().map(SsfDeliveryMethod::uri).toList());
        claims.put("configuration_endpoint", issuer + SsfTransmitterEndpointPaths.CONFIGURATION_PATH);
        claims.put("status_endpoint", issuer + SsfTransmitterEndpointPaths.STATUS_PATH);
        claims.put("add_subject_endpoint", issuer + SsfTransmitterEndpointPaths.ADD_SUBJECT_PATH);
        claims.put("remove_subject_endpoint", issuer + SsfTransmitterEndpointPaths.REMOVE_SUBJECT_PATH);
        claims.put("verification_endpoint", issuer + SsfTransmitterEndpointPaths.VERIFICATION_PATH);
        claims.put("authorization_schemes",
                settings.authorizationSchemes().stream().map((scheme) -> Map.of("spec_urn", scheme)).toList());
        claims.put("default_subjects", settings.defaultSubjects());
        return new SsfTransmitterMetadata(issuer, URI.create(issuer + SsfTransmitterEndpointPaths.JWKS_PATH), claims);
    }

}
