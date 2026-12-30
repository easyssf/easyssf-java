package org.easyssf.core;

import java.util.Map;

import org.easyssf.core.event.SsfEventFamily;
import org.easyssf.core.event.SsfEventTypes;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class SsfSettingsTests {

    @Test
    void appliesFamiliesAndAliasesAndDoesSoAgainWithoutHarm() {
        SsfSettings settings = SsfSettings.builder()
            .eventFamily("settings-acme", "https://settings.acme.example/events/")
            .eventAliases(Map.of("SettingsAcmeLogin", "https://settings.acme.example/events/login"))
            .build();

        settings.apply();
        settings.apply();

        assertThat(SsfEventFamily.named("settings-acme")).isNotNull()
            .isSameAs(SsfEventTypes.familyOf("SettingsAcmeLogin"));
        assertThat(SsfEventTypes.resolve("SettingsAcmeLogin")).isEqualTo("https://settings.acme.example/events/login");
    }

    @Test
    void namesTheFamilyThatIsRefused() {
        SsfSettings settings = SsfSettings.builder()
            .eventFamily("settings-mine", SsfEventFamily.CAEP.namespace())
            .build();

        assertThatExceptionOfType(SsfSettingsException.class).isThrownBy(settings::apply).satisfies((ex) -> {
            assertThat(ex.setting()).isEqualTo(SsfSettingsException.Setting.EVENT_FAMILY);
            assertThat(ex.name()).isEqualTo("settings-mine");
            assertThat(ex.value()).isEqualTo(SsfEventFamily.CAEP.namespace());
            assertThat(ex).hasMessageContaining("CAEP");
        });
        assertThat(SsfEventFamily.named("settings-mine")).isNull();
    }

    @Test
    void namesTheAliasThatIsRefused() {
        SsfSettings settings = SsfSettings.builder()
            .eventAlias("CaepSessionRevoked", "https://settings.acme.example/events/other")
            .build();

        assertThatExceptionOfType(SsfSettingsException.class).isThrownBy(settings::apply).satisfies((ex) -> {
            assertThat(ex.setting()).isEqualTo(SsfSettingsException.Setting.EVENT_ALIAS);
            assertThat(ex.name()).isEqualTo("CaepSessionRevoked");
            assertThat(ex.value()).isEqualTo("https://settings.acme.example/events/other");
        });
    }

    @Test
    void refusesAnAliasWithTheNameOfAFamilyOfTheSameSettings() {
        // families first: an alias with the name of a family is refused, whatever the
        // order they were given in
        SsfSettings settings = SsfSettings.builder()
            .eventAlias("settings-clash", "https://settings.clash.example/events/one")
            .eventFamily("settings-clash", "https://settings.clash.example/events/")
            .build();

        assertThatExceptionOfType(SsfSettingsException.class).isThrownBy(settings::apply)
            .satisfies((ex) -> assertThat(ex.setting()).isEqualTo(SsfSettingsException.Setting.EVENT_ALIAS));
    }

    @Test
    void isImmutable() {
        SsfSettings.Builder builder = SsfSettings.builder().eventFamily("a", "urn:a:");
        SsfSettings settings = builder.build();
        builder.eventFamily("b", "urn:b:");

        assertThat(settings.eventFamilies()).containsOnlyKeys("a");
        assertThat(settings.eventAliases()).isEmpty();
    }

    @Test
    void familyIsRegisteredWithItsEventTypesAndTheirAliases() {
        SsfSettings settings = SsfSettings.builder()
            .eventFamily("settings-fleet", "urn:settings:fleet:", java.util.List.of("parked", "moved"))
            .build();
        assertThat(settings.eventFamilies().get("settings-fleet").eventTypes()).containsExactly("parked", "moved");
        settings.apply();
        assertThat(org.easyssf.core.event.SsfEventTypes.resolve("SettingsFleetParked"))
            .isEqualTo("urn:settings:fleet:parked");
        assertThat(org.easyssf.core.event.SsfEventTypes.resolveAll(java.util.List.of("settings-fleet")))
            .containsExactly("urn:settings:fleet:moved", "urn:settings:fleet:parked");
    }

}
