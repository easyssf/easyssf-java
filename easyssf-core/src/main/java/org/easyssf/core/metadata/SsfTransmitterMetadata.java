package org.easyssf.core.metadata;

import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfVersion;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfCollections;
import org.easyssf.core.support.SsfTypeUtil;

/**
 * The transmitter configuration metadata published at
 * {@code .well-known/ssf-configuration} (SSF 1.0, section 7.1).
 *
 * @param issuer the transmitter issuer
 * @param jwksUri location of the transmitter's JWK Set, may be {@code null}
 * @param claims all members of the metadata document
 */
public record SsfTransmitterMetadata(
        String issuer,
        URI jwksUri,
        Map<String, Object> claims
) {

    /**
     * The {@code spec_version} of the final SSF 1.0 specification.
     * @deprecated use {@link SsfVersion#SSF_1_0}, where further versions will stand
     */
    @Deprecated(since = "0.10.0", forRemoval = true)
    public static final String SPEC_VERSION_1_0 = "1_0";

    public SsfTransmitterMetadata {
        claims = SsfCollections.copyOf((claims != null) ? claims : Map.of());
    }

    /**
     * Starts the metadata of a transmitter, for whoever publishes it: every member is
     * named once, by a method, and the issuer and the location of the keys of the record
     * are the ones of the document.
     * @param issuer the issuer of the transmitter ({@code issuer}, SSF 1.0, section 7.1)
     */
    public static Builder builder(String issuer) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        return new Builder(issuer);
    }

    /**
     * The metadata a document says, for whoever reads what a transmitter published: the
     * issuer and the location of the keys are taken from its members.
     * @param claims the members of the metadata document
     * @return the metadata
     * @throws IllegalArgumentException if the document names no {@code issuer}, which it
     * has to (SSF 1.0, section 7.1), or a {@code jwks_uri} that is no URI
     * @see #from(Map)
     */
    public static SsfTransmitterMetadata parse(Map<String, Object> claims) {
        SsfAssert.notNull(claims, "claims must not be null");
        String issuer = SsfTypeUtil.string(claims, "issuer");
        SsfAssert.isTrue(issuer != null, "issuer must be a string");
        return new SsfTransmitterMetadata(issuer, SsfTypeUtil.uri(claims, "jwks_uri"), claims);
    }

    /**
     * The lenient counterpart of {@link #parse(Map)}.
     * @param claims the members of a metadata document, may be {@code null}
     * @return the metadata, {@code null} for a document that is none: without an
     * {@code issuer}, or with a {@code jwks_uri} that is no URI
     */
    public static SsfTransmitterMetadata from(Map<String, Object> claims) {
        try {
            return (claims != null) ? parse(claims) : null;
        }
        catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * @return the version of the specification the transmitter implements
     * ({@code spec_version}), {@code null} if the transmitter does not say
     */
    public String specVersion() {
        return SsfTypeUtil.string(this.claims, "spec_version");
    }

    /**
     * @return the version of the specification the transmitter implements, the final one
     * or an implementer's draft; {@link SsfVersion#SSF_1_0_ID1} if the transmitter does
     * not say, which is what it is taken to implement then (SSF 1.0, section 7.1);
     * {@code null} for a version easyssf does not know
     * @see #specVersion()
     */
    public SsfVersion version() {
        return SsfVersion.from(specVersion());
    }

    /**
     * @return the delivery method URIs the transmitter supports
     * ({@code delivery_methods_supported}), empty if the transmitter does not say
     */
    public List<String> deliveryMethodsSupported() {
        return SsfTypeUtil.strings(this.claims, "delivery_methods_supported");
    }

    /**
     * @return whether the transmitter supports the delivery method; {@code true} as well
     * if it does not say which methods it supports
     */
    public boolean supportsDeliveryMethod(SsfDeliveryMethod method) {
        List<String> supported = deliveryMethodsSupported();
        return supported.isEmpty() || supported.contains(method.uri());
    }

    /**
     * @return the members of a complex subject the transmitter requires to be understood
     * ({@code critical_subject_members}), empty if none
     */
    public List<String> criticalSubjectMembers() {
        return SsfTypeUtil.strings(this.claims, "critical_subject_members");
    }

    /**
     * @return the authorization schemes of the management endpoints
     * ({@code authorization_schemes}), each with a {@code spec_urn}, empty if the
     * transmitter does not say
     */
    public List<Map<String, Object>> authorizationSchemes() {
        if (!(this.claims.get("authorization_schemes") instanceof List<?> schemes)) {
            return List.of();
        }
        return schemes.stream().filter(Map.class::isInstance).map(SsfTypeUtil::asMap).toList();
    }

    /**
     * @return which subjects a stream receives events for by default
     * ({@code default_subjects}): {@code ALL} or {@code NONE}, {@code null} if the
     * transmitter does not say
     */
    public String defaultSubjects() {
        return SsfTypeUtil.string(this.claims, "default_subjects");
    }

    /**
     * Endpoint to create, read, update and delete streams, may be {@code null}.
     */
    public URI configurationEndpoint() {
        return SsfTypeUtil.uri(this.claims, "configuration_endpoint");
    }

    /**
     * Endpoint to read and update the status of a stream, may be {@code null}.
     */
    public URI statusEndpoint() {
        return SsfTypeUtil.uri(this.claims, "status_endpoint");
    }

    /**
     * Endpoint to add subjects to a stream, may be {@code null}.
     */
    public URI addSubjectEndpoint() {
        return SsfTypeUtil.uri(this.claims, "add_subject_endpoint");
    }

    /**
     * Endpoint to remove subjects from a stream, may be {@code null}.
     */
    public URI removeSubjectEndpoint() {
        return SsfTypeUtil.uri(this.claims, "remove_subject_endpoint");
    }

    /**
     * Endpoint to request a verification event, may be {@code null}.
     */
    public URI verificationEndpoint() {
        return SsfTypeUtil.uri(this.claims, "verification_endpoint");
    }

    /**
     * Builds {@link SsfTransmitterMetadata}. A member that is not set is left out of the
     * document; the members are written in the order of SSF 1.0, section 7.1, and what
     * {@link #claim(String, Object)} adds after them.
     */
    public static final class Builder {

        private final String issuer;

        private String specVersion;

        private URI jwksUri;

        private List<String> deliveryMethodsSupported;

        private URI configurationEndpoint;

        private URI statusEndpoint;

        private URI addSubjectEndpoint;

        private URI removeSubjectEndpoint;

        private URI verificationEndpoint;

        private List<String> criticalSubjectMembers;

        private List<String> authorizationSchemes;

        private String defaultSubjects;

        private final Map<String, Object> further = new LinkedHashMap<>();

        private Builder(String issuer) {
            this.issuer = issuer;
        }

        /**
         * @param version the version of the specification the transmitter implements
         * ({@code spec_version})
         */
        public Builder specVersion(SsfVersion version) {
            this.specVersion = (version != null) ? version.value() : null;
            return this;
        }

        /**
         * @param jwksUri where the keys the transmitter signs with are published
         * ({@code jwks_uri})
         */
        public Builder jwksUri(URI jwksUri) {
            this.jwksUri = jwksUri;
            return this;
        }

        /**
         * @param deliveryMethods the delivery methods the transmitter supports
         * ({@code delivery_methods_supported}), by their names of SSF 1.0
         */
        public Builder deliveryMethodsSupported(Collection<SsfDeliveryMethod> deliveryMethods) {
            this.deliveryMethodsSupported = (deliveryMethods != null)
                    ? deliveryMethods.stream().map(SsfDeliveryMethod::uri).toList() : null;
            return this;
        }

        /**
         * @param configurationEndpoint where streams are created, read, changed and
         * deleted ({@code configuration_endpoint})
         */
        public Builder configurationEndpoint(URI configurationEndpoint) {
            this.configurationEndpoint = configurationEndpoint;
            return this;
        }

        /**
         * @param statusEndpoint where the status of a stream is read and changed
         * ({@code status_endpoint})
         */
        public Builder statusEndpoint(URI statusEndpoint) {
            this.statusEndpoint = statusEndpoint;
            return this;
        }

        /**
         * @param addSubjectEndpoint {@code add_subject_endpoint}
         */
        public Builder addSubjectEndpoint(URI addSubjectEndpoint) {
            this.addSubjectEndpoint = addSubjectEndpoint;
            return this;
        }

        /**
         * @param removeSubjectEndpoint {@code remove_subject_endpoint}
         */
        public Builder removeSubjectEndpoint(URI removeSubjectEndpoint) {
            this.removeSubjectEndpoint = removeSubjectEndpoint;
            return this;
        }

        /**
         * @param verificationEndpoint where a verification event is asked for
         * ({@code verification_endpoint})
         */
        public Builder verificationEndpoint(URI verificationEndpoint) {
            this.verificationEndpoint = verificationEndpoint;
            return this;
        }

        /**
         * @param criticalSubjectMembers the members of a complex subject a receiver has
         * to understand ({@code critical_subject_members})
         */
        public Builder criticalSubjectMembers(Collection<String> criticalSubjectMembers) {
            this.criticalSubjectMembers = (criticalSubjectMembers != null) ? List.copyOf(criticalSubjectMembers) : null;
            return this;
        }

        /**
         * @param specUrns the authorization schemes of the management endpoints
         * ({@code authorization_schemes}), each by its {@code spec_urn}, such as
         * {@code urn:ietf:rfc:6749}
         */
        public Builder authorizationSchemes(Collection<String> specUrns) {
            this.authorizationSchemes = (specUrns != null) ? List.copyOf(specUrns) : null;
            return this;
        }

        /**
         * @param defaultSubjects {@code ALL} or {@code NONE} ({@code default_subjects})
         */
        public Builder defaultSubjects(String defaultSubjects) {
            this.defaultSubjects = defaultSubjects;
            return this;
        }

        /**
         * Adds a member the builder has no method for.
         * @param name the name of the member
         * @param value its value, {@code null} to leave it out
         */
        public Builder claim(String name, Object value) {
            SsfAssert.hasText(name, "name must not be empty");
            if (value != null) {
                this.further.put(name, value);
            }
            else {
                this.further.remove(name);
            }
            return this;
        }

        public SsfTransmitterMetadata build() {
            Map<String, Object> claims = new LinkedHashMap<>();
            put(claims, "spec_version", this.specVersion);
            claims.put("issuer", this.issuer);
            put(claims, "jwks_uri", this.jwksUri);
            put(claims, "delivery_methods_supported", this.deliveryMethodsSupported);
            put(claims, "configuration_endpoint", this.configurationEndpoint);
            put(claims, "status_endpoint", this.statusEndpoint);
            put(claims, "add_subject_endpoint", this.addSubjectEndpoint);
            put(claims, "remove_subject_endpoint", this.removeSubjectEndpoint);
            put(claims, "verification_endpoint", this.verificationEndpoint);
            put(claims, "critical_subject_members", this.criticalSubjectMembers);
            if (this.authorizationSchemes != null) {
                claims.put("authorization_schemes",
                        this.authorizationSchemes.stream().map((scheme) -> Map.of("spec_urn", scheme)).toList());
            }
            put(claims, "default_subjects", this.defaultSubjects);
            claims.putAll(this.further);
            return new SsfTransmitterMetadata(this.issuer, this.jwksUri, claims);
        }

        private static void put(Map<String, Object> claims, String name, Object value) {
            if (value != null) {
                claims.put(name, (value instanceof URI uri) ? uri.toString() : value);
            }
        }

    }

}
