package org.easyssf.core.event;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SsfEventTypesTests {

    private static final String ACME_LOGIN = "https://events.acme.example/login";

    @Test
    void resolvesBuiltInAliasesAndPassesUrisThrough() {
        assertThat(SsfEventTypes.resolve("CaepSessionRevoked")).isEqualTo(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(SsfEventTypes.resolve(ACME_LOGIN)).isEqualTo(ACME_LOGIN);
        assertThat(SsfEventTypes.aliasOf(SsfEventTypes.CAEP_SESSION_REVOKED)).isEqualTo("CaepSessionRevoked");
        assertThat(SsfEventTypes.aliasOf(ACME_LOGIN)).isEqualTo(ACME_LOGIN);
        assertThat(SsfEventTypes.isAlias("CaepSessionRevoked")).isTrue();
        assertThat(SsfEventTypes.isAlias(ACME_LOGIN)).isFalse();
    }

    @Test
    void scimEventTypesAreUrnsWithAliases() {
        assertThat(SsfEventTypes.resolve("ScimProvCreateFull"))
            .isEqualTo("urn:ietf:params:scim:event:prov:create:full");
        assertThat(SsfEventTypes.aliasOf(SsfEventTypes.SCIM_PROV_DEACTIVATE)).isEqualTo("ScimProvDeactivate");
        assertThat(SsfEventTypes.aliasOf(SsfEventTypes.SCIM_MISC_ASYNC_RESPONSE)).isEqualTo("ScimMiscAsyncResponse");
        assertThat(SsfEventTypes.aliases()).containsEntry("ScimFeedRemove", SsfEventTypes.SCIM_FEED_REMOVE);
    }

    @Test
    void registeredAliasResolvesLikeABuiltInOne() {
        SsfEventTypes.registerAlias("AcmeLogin", ACME_LOGIN);
        assertThat(SsfEventTypes.resolve("AcmeLogin")).isEqualTo(ACME_LOGIN);
        assertThat(SsfEventTypes.aliasOf(ACME_LOGIN)).isEqualTo("AcmeLogin");
        assertThat(SsfEventTypes.aliases()).containsEntry("AcmeLogin", ACME_LOGIN)
            .containsEntry("CaepSessionRevoked", SsfEventTypes.CAEP_SESSION_REVOKED);
        // registering the same mapping again is fine
        SsfEventTypes.registerAlias("AcmeLogin", ACME_LOGIN);
    }

    @Test
    void aliasCannotBeMappedToAnotherUri() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventTypes.registerAlias("CaepSessionRevoked", ACME_LOGIN))
            .withMessageContaining("already mapped");
        SsfEventTypes.registerAlias("AcmeLogout", "https://events.acme.example/logout");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventTypes.registerAlias("AcmeLogout", "https://events.acme.example/other"))
            .withMessageContaining("already mapped");
        assertThat(SsfEventTypes.resolve("CaepSessionRevoked")).isEqualTo(SsfEventTypes.CAEP_SESSION_REVOKED);
    }

    @Test
    void uriMayHaveSeveralAliasesAndKeepsTheFirstForDisplay() {
        SsfEventTypes.registerAlias("SessionRevoked", SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(SsfEventTypes.resolve("SessionRevoked")).isEqualTo(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(SsfEventTypes.aliasOf(SsfEventTypes.CAEP_SESSION_REVOKED)).isEqualTo("CaepSessionRevoked");
    }

    @Test
    void rejectsMalformedAliasesAndUris() {
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventTypes.registerAlias("", ACME_LOGIN));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventTypes.registerAlias("urn:x", ACME_LOGIN));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventTypes.registerAlias("a/b", ACME_LOGIN));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventTypes.registerAlias(" Acme", ACME_LOGIN));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventTypes.registerAlias("Acme", "login"));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventTypes.registerAlias("Acme", null));
    }

    @Test
    void eventTypeIsOfTheFamilyWhoseNamespaceItIsIn() {
        assertThat(SsfEventTypes.familyOf("CaepSessionRevoked")).isEqualTo(SsfEventFamily.CAEP);
        assertThat(SsfEventTypes.familyOf(SsfEventTypes.RISC_ACCOUNT_DISABLED)).isEqualTo(SsfEventFamily.RISC);
        assertThat(SsfEventTypes.familyOf("ScimProvDeactivate")).isEqualTo(SsfEventFamily.SCIM);
        assertThat(SsfEventTypes.familyOf(SsfEventTypes.SSF_STREAM_VERIFICATION)).isEqualTo(SsfEventFamily.SSF);
        // a later event of a specification, before there is a constant for it
        assertThat(SsfEventTypes.familyOf(SsfEventFamily.CAEP.namespace() + "something-new"))
            .isEqualTo(SsfEventFamily.CAEP);
        assertThat(SsfEventTypes.isCaepEvent(SsfEventFamily.CAEP.namespace() + "something-new")).isTrue();
        // and what is of no specification
        // a profile that is a draft: its family is known, its event types are the
        // application's to name
        String wise = "https://schemas.openid.net/secevent/wise/event-type/credential-revoked";
        assertThat(SsfEventTypes.familyOf(wise)).isEqualTo(SsfEventFamily.WISE);
        assertThat(SsfEventTypes.eventTypes(SsfEventFamily.WISE)).isEmpty();
        assertThat(SsfEventTypes.eventTypes())
            .noneMatch((eventType) -> SsfEventFamily.of(eventType) == SsfEventFamily.WISE);
        assertThat(SsfEventTypes.familyOf("https://vendor.example/events/thing")).isNull();
        assertThat(SsfEventTypes.familyOf("NoSuchAlias")).isNull();
        assertThat(SsfEventTypes.familyOf(null)).isNull();
        assertThat(SsfEventTypes.isRiscEvent(null)).isFalse();
    }

    @Test
    void eventTypesAreListedByFamilyInTheOrderOfTheirSpecifications() {
        assertThat(SsfEventTypes.eventTypes(SsfEventFamily.SSF)).containsExactly(SsfEventTypes.SSF_STREAM_VERIFICATION,
                SsfEventTypes.SSF_STREAM_UPDATED);
        assertThat(SsfEventTypes.eventTypes(SsfEventFamily.CAEP))
            .startsWith(SsfEventTypes.CAEP_SESSION_REVOKED, SsfEventTypes.CAEP_TOKEN_CLAIMS_CHANGE)
            .allMatch(SsfEventTypes::isCaepEvent)
            .hasSize(8);
        assertThat(SsfEventTypes.eventTypes(SsfEventFamily.RISC)).allMatch(SsfEventTypes::isRiscEvent)
            .contains(SsfEventTypes.RISC_ACCOUNT_DISABLED);
        assertThat(SsfEventTypes.eventTypes(SsfEventFamily.SCIM)).contains(SsfEventTypes.SCIM_PROV_DEACTIVATE);
    }

    @Test
    void whatAStreamCanDeliverIsWithoutTheEventsAboutTheStreamAndWithoutAliasesOfTheApplication() {
        SsfEventTypes.registerAlias("VendorThingHappened", "https://vendor.example/events/thing-happened");
        java.util.List<String> all = SsfEventTypes.eventTypes();
        assertThat(all).doesNotContain(SsfEventTypes.SSF_STREAM_VERIFICATION, SsfEventTypes.SSF_STREAM_UPDATED,
                "https://vendor.example/events/thing-happened");
        // family by family
        java.util.List<String> byFamily = new java.util.ArrayList<>(SsfEventTypes.eventTypes(SsfEventFamily.CAEP));
        byFamily.addAll(SsfEventTypes.eventTypes(SsfEventFamily.RISC));
        byFamily.addAll(SsfEventTypes.eventTypes(SsfEventFamily.SCIM));
        assertThat(all).containsExactlyElementsOf(byFamily);
        // the alias is there to be named all the same
        assertThat(SsfEventTypes.resolve("VendorThingHappened"))
            .isEqualTo("https://vendor.example/events/thing-happened");
    }

    @Test
    void nameOfAConfigurationThatIsNoEventTypeIsToldFromOne() {
        assertThat(SsfEventTypes.resolveName("CaepSessionRevokd")).isNull();
        assertThat(SsfEventTypes.resolveName("not a uri")).isNull();
        assertThat(SsfEventTypes.resolveName(null)).isNull();
    }

    @Test
    void nameOfAConfigurationIsFoundWhateverItsCaseIs() {
        assertThat(SsfEventTypes.resolveName("CaepSessionRevoked")).isEqualTo(SsfEventTypes.CAEP_SESSION_REVOKED);
        // as an environment variable has it
        assertThat(SsfEventTypes.resolveName("caepsessionrevoked")).isEqualTo(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(SsfEventTypes.resolveName("https://vendor.example/events/other"))
            .isEqualTo("https://vendor.example/events/other");
        // two aliases that differ by their case only name two event types: neither
        SsfEventTypes.registerAlias("VendorCaseOne", "https://vendor.example/events/case-one");
        SsfEventTypes.registerAlias("vendorcaseone", "https://vendor.example/events/case-two");
        assertThat(SsfEventTypes.resolveName("VENDORCASEONE")).isNull();
        assertThat(SsfEventTypes.resolveName("VendorCaseOne")).isEqualTo("https://vendor.example/events/case-one");
    }

}
