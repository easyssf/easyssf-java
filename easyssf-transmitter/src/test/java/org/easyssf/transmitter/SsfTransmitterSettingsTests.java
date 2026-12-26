package org.easyssf.transmitter;

import java.util.List;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.metadata.SsfTransmitterMetadata;
import org.easyssf.transmitter.metadata.DefaultSsfTransmitterMetadataProvider;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SsfTransmitterSettingsTests {

    private static final String ISSUER = "https://ssf.example/tenants/acme";

    @Test
    void issuerHasToBeAnHttpsUrlWithoutQueryAndFragment() {
        for (String issuer : List.of("http://ssf.example", "ssf.example", "https:///tenants/acme",
                "https://ssf.example?tenant=acme", "https://ssf.example#acme", " ")) {
            assertThatIllegalArgumentException().as(issuer).isThrownBy(() -> SsfTransmitterSettings.builder(issuer));
        }
    }

    @Test
    void issuerWithoutTlsHasToBeALoopbackAddress() {
        for (String issuer : List.of("http://idp.example", "http://127.attacker.example", "http://localhost.example",
                "http://10.0.0.1:9000")) {
            assertThatIllegalArgumentException().as(issuer).isThrownBy(() -> SsfTransmitterSettings.builder(issuer));
        }
        // a transmitter on the machine of a developer
        assertThat(SsfTransmitterSettings.builder("http://localhost:9000").build().isLocal()).isTrue();
        assertThat(SsfTransmitterSettings.builder("http://127.0.0.1:9000/tenants/one").build().isLocal()).isTrue();
        assertThat(SsfTransmitterSettings.builder("https://localhost:9443").build().isLocal()).isFalse();
        assertThat(SsfTransmitterSettings.builder("https://idp.example").build().isLocal()).isFalse();
    }

    @Test
    void settingsThatMakeNoSenseAreRefused() {
        SsfTransmitterSettings.Builder builder = SsfTransmitterSettings.builder(ISSUER);
        assertThatIllegalArgumentException().isThrownBy(() -> builder.defaultSubjects("SOME"));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.eventsSupported(List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.deliveryMethods(List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.authorizationSchemes(List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxPollEvents(0));
    }

    @Test
    void defaultsOfferEverythingToEveryone() {
        SsfTransmitterSettings settings = SsfTransmitterSettings.builder(ISSUER + "/").build();
        assertThat(settings.issuer()).isEqualTo(ISSUER);
        assertThat(settings.deliveryMethods()).containsExactlyInAnyOrder(SsfDeliveryMethod.PUSH,
                SsfDeliveryMethod.POLL);
        assertThat(settings.defaultSubjects()).isEqualTo(SsfTransmitterSettings.DEFAULT_SUBJECTS_ALL);
        assertThat(settings.deliversRegisteredSubjectsOnly()).isFalse();
        assertThat(settings.audience("receiver")).containsExactly("receiver");
        assertThat(settings.maxPollEvents()).isEqualTo(100);
        assertThat(settings.eventsSupported())
            .contains(SsfEventTypes.CAEP_SESSION_REVOKED, SsfEventTypes.RISC_ACCOUNT_DISABLED,
                    SsfEventTypes.SCIM_PROV_DEACTIVATE)
            // what a transmitter sends about the stream itself is not asked for
            .doesNotContain(SsfEventTypes.SSF_STREAM_VERIFICATION, SsfEventTypes.SSF_STREAM_UPDATED)
            .doesNotHaveDuplicates();
    }

    @Test
    void metadataFollowsFromTheSettings() {
        SsfTransmitterSettings settings = SsfTransmitterSettings.builder(ISSUER)
            .deliveryMethods(SsfDeliveryMethod.POLL)
            .defaultSubjects(SsfTransmitterSettings.DEFAULT_SUBJECTS_NONE)
            .authorizationSchemes("urn:ietf:rfc:6749")
            .build();
        DefaultSsfTransmitterMetadataProvider provider = new DefaultSsfTransmitterMetadataProvider();
        SsfTransmitterMetadata metadata = provider.getMetadata(settings);

        assertThat(metadata.issuer()).isEqualTo(ISSUER);
        assertThat(metadata.jwksUri()).hasToString(ISSUER + "/jwks");
        assertThat(metadata.deliveryMethodsSupported()).containsExactly(SsfDeliveryMethod.POLL.uri());
        assertThat(metadata.defaultSubjects()).isEqualTo("NONE");
        assertThat(metadata.authorizationSchemes()).containsExactly(java.util.Map.of("spec_urn", "urn:ietf:rfc:6749"));
        assertThat(provider.getPollEndpoint(settings, "stream-1")).hasToString(ISSUER + "/poll/stream-1");
        // one provider serves any number of transmitters
        assertThat(provider.getMetadata(SsfTransmitterSettings.builder("https://other.example").build()).issuer())
            .isEqualTo("https://other.example");
    }

    @Test
    void settingsOfAnotherTenantAreMadeFromTheseWithoutChangingThem() {
        SsfTransmitterSettings acme = SsfTransmitterSettings.builder(ISSUER)
            .eventsSupported("CaepSessionRevoked")
            .maxPollEvents(10)
            .build();
        SsfTransmitterSettings changed = acme.toBuilder().eventsSupported("CaepCredentialChange").build();

        assertThat(changed.issuer()).isEqualTo(ISSUER);
        assertThat(changed.maxPollEvents()).isEqualTo(10);
        assertThat(changed.eventsSupported()).containsExactly(SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        assertThat(acme.eventsSupported()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED);
    }

    @Test
    void eventTypesOfTheApplicationAreOfferedWhenTheyAreNamedByAliasOrUri() {
        SsfEventTypes.registerAlias("VendorDoorOpened", "https://vendor.example/events/door-opened");
        // not by default: the default is what the specifications define
        assertThat(SsfTransmitterSettings.builder("https://transmitter.example").build().eventsSupported())
            .isEqualTo(SsfEventTypes.eventTypes())
            .doesNotContain("https://vendor.example/events/door-opened");
        SsfTransmitterSettings settings = SsfTransmitterSettings.builder("https://transmitter.example")
            .eventsSupported("CaepSessionRevoked", "VendorDoorOpened", "https://vendor.example/events/other")
            .build();
        assertThat(settings.eventsSupported()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED,
                "https://vendor.example/events/door-opened", "https://vendor.example/events/other");
    }

}
