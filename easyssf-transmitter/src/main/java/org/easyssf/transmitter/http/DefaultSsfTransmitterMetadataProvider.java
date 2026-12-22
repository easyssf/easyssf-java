package org.easyssf.transmitter.http;

import java.net.URI;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.SsfTransmitterMetadataProvider;

/**
 * The metadata of a transmitter whose endpoints are the ones of
 * {@link SsfTransmitterEndpoints}, below its issuer.
 */
public class DefaultSsfTransmitterMetadataProvider implements SsfTransmitterMetadataProvider {

    private final String issuer;

    private volatile Set<SsfDeliveryMethod> deliveryMethods = EnumSet.allOf(SsfDeliveryMethod.class);

    private volatile List<String> authorizationSchemes = List.of("urn:ietf:rfc:6750");

    private volatile String defaultSubjects = DEFAULT_SUBJECTS_ALL;

    /**
     * @param issuer the issuer of the transmitter, an https URL without query and
     * fragment (SSF 1.0, section 7.1); the endpoints are below it
     */
    public DefaultSsfTransmitterMetadataProvider(String issuer) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        URI uri = URI.create(issuer);
        SsfAssert.isTrue("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null,
                "issuer must be an https URL");
        SsfAssert.isTrue(uri.getQuery() == null && uri.getFragment() == null,
                "issuer must not have a query or fragment");
        this.issuer = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
    }

    /**
     * Sets the delivery methods receivers may ask for, both by default. Without
     * {@link SsfDeliveryMethod#POLL} a stream has to name its delivery.
     */
    public void setDeliveryMethods(Collection<SsfDeliveryMethod> deliveryMethods) {
        SsfAssert.notEmpty(deliveryMethods, "deliveryMethods must not be empty");
        this.deliveryMethods = EnumSet.copyOf(deliveryMethods);
    }

    /**
     * Sets the {@code spec_urn}s of the {@code authorization_schemes} (SSF 1.0, section
     * 7.1.1), {@code urn:ietf:rfc:6750} by default. The CAEP Interoperability Profile 1.0
     * (section 2.3.7) asks for {@code urn:ietf:rfc:6749}.
     */
    public void setAuthorizationSchemes(Collection<String> authorizationSchemes) {
        SsfAssert.notEmpty(authorizationSchemes, "authorizationSchemes must not be empty");
        this.authorizationSchemes = List.copyOf(authorizationSchemes);
    }

    /**
     * Sets which subjects a stream gets events for when none were added to it:
     * {@link #DEFAULT_SUBJECTS_ALL} (the default) or {@link #DEFAULT_SUBJECTS_NONE}.
     */
    public void setDefaultSubjects(String defaultSubjects) {
        SsfAssert.isTrue(DEFAULT_SUBJECTS_ALL.equals(defaultSubjects) || DEFAULT_SUBJECTS_NONE.equals(defaultSubjects),
                "defaultSubjects must be ALL or NONE");
        this.defaultSubjects = defaultSubjects;
    }

    @Override
    public URI getPollEndpoint(String streamId) {
        SsfAssert.hasText(streamId, "streamId must not be empty");
        return URI.create(this.issuer + SsfTransmitterEndpoints.POLL_PATH + "/" + streamId);
    }

    @Override
    public SsfTransmitterMetadata getMetadata() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("spec_version", SsfTransmitterMetadata.SPEC_VERSION_1_0);
        claims.put("issuer", this.issuer);
        claims.put("jwks_uri", this.issuer + SsfTransmitterEndpoints.JWKS_PATH);
        claims.put("delivery_methods_supported", this.deliveryMethods.stream().map(SsfDeliveryMethod::uri).toList());
        claims.put("configuration_endpoint", this.issuer + SsfTransmitterEndpoints.CONFIGURATION_PATH);
        claims.put("status_endpoint", this.issuer + SsfTransmitterEndpoints.STATUS_PATH);
        claims.put("add_subject_endpoint", this.issuer + SsfTransmitterEndpoints.ADD_SUBJECT_PATH);
        claims.put("remove_subject_endpoint", this.issuer + SsfTransmitterEndpoints.REMOVE_SUBJECT_PATH);
        claims.put("verification_endpoint", this.issuer + SsfTransmitterEndpoints.VERIFICATION_PATH);
        claims.put("authorization_schemes",
                this.authorizationSchemes.stream().map((scheme) -> Map.of("spec_urn", scheme)).toList());
        claims.put("default_subjects", this.defaultSubjects);
        return new SsfTransmitterMetadata(this.issuer, URI.create(this.issuer + SsfTransmitterEndpoints.JWKS_PATH),
                claims);
    }

}
