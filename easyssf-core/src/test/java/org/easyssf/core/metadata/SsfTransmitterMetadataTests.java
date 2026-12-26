package org.easyssf.core.metadata;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfVersion;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SsfTransmitterMetadataTests {

    @Test
    void versionEasyssfDoesNotKnowIsNoVersionAndStaysReadable() {
        SsfTransmitterMetadata metadata = new SsfTransmitterMetadata("https://tr.example", null,
                Map.of("spec_version", "2_0"));
        assertThat(metadata.version()).isNull();
        assertThat(metadata.specVersion()).isEqualTo("2_0");
        assertThat(SsfVersion.from("1_0-id1")).isNull();
        assertThat(SsfVersion.from("")).isNull();
    }

    @Test
    void transmitterThatNamesNoVersionImplementsTheFirstDraft() {
        // SSF 1.0, section 7.1
        SsfTransmitterMetadata metadata = new SsfTransmitterMetadata("https://tr.example", null, Map.of());
        assertThat(metadata.specVersion()).isNull();
        assertThat(metadata.version()).isSameAs(SsfVersion.SSF_1_0_ID1);
    }

    @Test
    void versionIsTheFinalSpecificationOrAnImplementersDraft() {
        assertThat(SsfVersion.from("1_0")).isSameAs(SsfVersion.SSF_1_0);
        assertThat(SsfVersion.SSF_1_0.value()).isEqualTo("1_0");
        assertThat(SsfVersion.SSF_1_0.isDraft()).isFalse();
        assertThat(new SsfTransmitterMetadata("https://tr.example", null, Map.of("spec_version", "1_0-ID2")).version())
            .isSameAs(SsfVersion.SSF_1_0_ID2);
        assertThat(SsfVersion.from("1_0-ID3")).isSameAs(SsfVersion.SSF_1_0_ID3);
        assertThat(SsfVersion.SSF_1_0_ID1.isDraft()).isTrue();
        // in the order they were published
        assertThat(SsfVersion.SSF_1_0_ID3).isLessThan(SsfVersion.SSF_1_0);
    }

    @Test
    void exposesTheMembersOfTheFinalSpecification() {
        Map<String, Object> claims = Map.of("issuer", "https://tr.example", "spec_version", "1_0",
                "delivery_methods_supported", List.of(SsfDeliveryMethod.PUSH.uri()), "critical_subject_members",
                List.of("user", "tenant"), "authorization_schemes", List.of(Map.of("spec_urn", "urn:ietf:rfc:6749")),
                "default_subjects", "ALL");
        SsfTransmitterMetadata metadata = new SsfTransmitterMetadata("https://tr.example", null, claims);
        assertThat(metadata.specVersion()).isEqualTo("1_0");
        assertThat(metadata.version()).isEqualTo(SsfVersion.SSF_1_0);
        assertThat(metadata.deliveryMethodsSupported()).containsExactly(SsfDeliveryMethod.PUSH.uri());
        assertThat(metadata.supportsDeliveryMethod(SsfDeliveryMethod.PUSH)).isTrue();
        assertThat(metadata.supportsDeliveryMethod(SsfDeliveryMethod.POLL)).isFalse();
        assertThat(metadata.criticalSubjectMembers()).containsExactly("user", "tenant");
        assertThat(metadata.authorizationSchemes()).singleElement()
            .satisfies((scheme) -> assertThat(scheme).containsEntry("spec_urn", "urn:ietf:rfc:6749"));
        assertThat(metadata.defaultSubjects()).isEqualTo("ALL");
    }

    @Test
    void absentMembersAreEmptyAndEveryDeliveryMethodIsAssumedToBeSupported() {
        SsfTransmitterMetadata metadata = new SsfTransmitterMetadata("https://tr.example",
                URI.create("https://tr.example/jwks"), Map.of("issuer", "https://tr.example"));
        assertThat(metadata.specVersion()).isNull();
        assertThat(metadata.deliveryMethodsSupported()).isEmpty();
        assertThat(metadata.supportsDeliveryMethod(SsfDeliveryMethod.POLL)).isTrue();
        assertThat(metadata.criticalSubjectMembers()).isEmpty();
        assertThat(metadata.authorizationSchemes()).isEmpty();
        assertThat(metadata.defaultSubjects()).isNull();
        assertThat(metadata.configurationEndpoint()).isNull();
    }

    @Test
    void claimsAreCopiedAndUnmodifiable() {
        Map<String, Object> claims = new HashMap<>(Map.of("issuer", "https://tr.example"));
        SsfTransmitterMetadata metadata = new SsfTransmitterMetadata("https://tr.example", null, claims);
        claims.put("spec_version", "1_0");
        assertThat(metadata.specVersion()).isNull();
        assertThatThrownBy(() -> metadata.claims().put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void documentThatIsNoMetadataIsRefusedOrNoMetadata() {
        // SSF 1.0, section 7.1: the issuer is required
        assertThatIllegalArgumentException().isThrownBy(() -> SsfTransmitterMetadata.parse(Map.of()))
            .withMessageContaining("issuer");
        assertThatIllegalArgumentException().isThrownBy(() -> SsfTransmitterMetadata.parse(Map.of("issuer", 7)));
        assertThatIllegalArgumentException().isThrownBy(
                () -> SsfTransmitterMetadata.parse(Map.of("issuer", "https://tr.example", "jwks_uri", "not a uri")));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfTransmitterMetadata.parse(null));
        assertThat(SsfTransmitterMetadata.from(null)).isNull();
        assertThat(SsfTransmitterMetadata.from(Map.of())).isNull();
        assertThat(SsfTransmitterMetadata.from(Map.of("issuer", "https://tr.example", "jwks_uri", "not a uri")))
            .isNull();
    }

    @Test
    void metadataIsReadBackFromItsMembers() {
        Map<String, Object> claims = Map.of("issuer", "https://tr.example", "jwks_uri", "https://tr.example/jwks",
                "spec_version", "1_0");
        SsfTransmitterMetadata metadata = SsfTransmitterMetadata.parse(claims);
        assertThat(metadata.issuer()).isEqualTo("https://tr.example");
        assertThat(metadata.jwksUri()).isEqualTo(java.net.URI.create("https://tr.example/jwks"));
        assertThat(metadata.claims()).isEqualTo(claims);
        // what was written is what is read
        assertThat(SsfTransmitterMetadata.from(metadata.claims())).isEqualTo(metadata);
        assertThat(SsfTransmitterMetadata.parse(Map.of("issuer", "https://tr.example")).jwksUri()).isNull();
    }

    @Test
    void builderWritesEveryMemberOnceAndReadsBackAsItWasBuilt() {
        assertThatIllegalArgumentException().isThrownBy(() -> SsfTransmitterMetadata.builder(" "));
        SsfTransmitterMetadata metadata = SsfTransmitterMetadata.builder("https://tr.example")
            .specVersion(org.easyssf.core.SsfVersion.SSF_1_0)
            .jwksUri(java.net.URI.create("https://tr.example/jwks"))
            .deliveryMethodsSupported(
                    java.util.List.of(org.easyssf.core.SsfDeliveryMethod.PUSH, org.easyssf.core.SsfDeliveryMethod.POLL))
            .configurationEndpoint(java.net.URI.create("https://tr.example/streams"))
            .statusEndpoint(java.net.URI.create("https://tr.example/status"))
            .addSubjectEndpoint(java.net.URI.create("https://tr.example/subjects:add"))
            .removeSubjectEndpoint(java.net.URI.create("https://tr.example/subjects:remove"))
            .verificationEndpoint(java.net.URI.create("https://tr.example/verify"))
            .criticalSubjectMembers(java.util.List.of("tenant"))
            .authorizationSchemes(java.util.List.of("urn:ietf:rfc:6749"))
            .defaultSubjects("NONE")
            .claim("x_vendor", "easyssf")
            .build();
        // SSF 1.0, section 7.1, in its order, and what was added after it
        assertThat(metadata.claims().keySet()).containsExactly("spec_version", "issuer", "jwks_uri",
                "delivery_methods_supported", "configuration_endpoint", "status_endpoint", "add_subject_endpoint",
                "remove_subject_endpoint", "verification_endpoint", "critical_subject_members", "authorization_schemes",
                "default_subjects", "x_vendor");
        assertThat(metadata.issuer()).isEqualTo("https://tr.example");
        assertThat(metadata.jwksUri()).isEqualTo(java.net.URI.create("https://tr.example/jwks"));
        assertThat(metadata.claims()).containsEntry("jwks_uri", "https://tr.example/jwks")
            .containsEntry("delivery_methods_supported", java.util.List.of("urn:ietf:rfc:8935", "urn:ietf:rfc:8936"))
            .containsEntry("authorization_schemes", java.util.List.of(Map.of("spec_urn", "urn:ietf:rfc:6749")));
        assertThat(metadata.version()).isEqualTo(org.easyssf.core.SsfVersion.SSF_1_0);
        assertThat(metadata.statusEndpoint()).isEqualTo(java.net.URI.create("https://tr.example/status"));
        assertThat(metadata.criticalSubjectMembers()).containsExactly("tenant");
        assertThat(SsfTransmitterMetadata.parse(metadata.claims())).isEqualTo(metadata);

        // what is not set is not written
        assertThat(SsfTransmitterMetadata.builder("https://tr.example").build().claims()).containsOnlyKeys("issuer");
    }

}
