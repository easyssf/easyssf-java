package org.easyssf.core.event;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
        // a profile that is a draft is of no family until the application registers one
        assertThat(SsfEventTypes.familyOf("https://schemas.openid.example/draft/event-type/thing")).isNull();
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

    @Test
    void familyOfAnApplicationIsRegisteredAndFoundLikeTheOnesOfTheSpecifications() {
        String namespace = "https://schemas.openid.net/secevent/wise/event-type/";
        SsfEventFamily wise = SsfEventFamily.register("wise", namespace);
        assertThat(wise.name()).isEqualTo("wise");
        assertThat(wise.namespace()).isEqualTo(namespace);
        assertThat(wise.isBuiltIn()).isFalse();
        assertThat(SsfEventFamily.CAEP.isBuiltIn()).isTrue();
        // once more is the same family
        assertThat(SsfEventFamily.register("wise", namespace)).isSameAs(wise);
        assertThat(SsfEventFamily.named("WISE")).isSameAs(wise);
        assertThat(SsfEventFamily.named("caep")).isSameAs(SsfEventFamily.CAEP);
        assertThat(SsfEventFamily.named("no-such-family")).isNull();
        assertThat(SsfEventFamily.values())
            .startsWith(SsfEventFamily.SSF, SsfEventFamily.CAEP, SsfEventFamily.RISC, SsfEventFamily.SCIM)
            .contains(wise);
        assertThat(SsfEventFamily.names()).contains("caep", "wise");
        assertThat(SsfEventTypes.familyOf(namespace + "credential-revoked")).isSameAs(wise);
        // its event types are the ones the application has an alias for
        assertThat(SsfEventTypes.eventTypes(wise)).isEmpty();
        SsfEventTypes.registerAlias("WiseCredentialRevoked", namespace + "credential-revoked");
        assertThat(SsfEventTypes.eventTypes(wise)).containsExactly(namespace + "credential-revoked");
        // and none of what a stream delivers by default
        assertThat(SsfEventTypes.eventTypes()).doesNotContain(namespace + "credential-revoked");
    }

    @Test
    void familyThatWouldTakeTheNameOrTheNamespaceOfAnotherIsRefused() {
        SsfEventFamily.register("vendor-one", "https://vendor-one.example/events/");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventFamily.register("vendor-one", "https://elsewhere.example/events/"))
            .withMessageContaining("vendor-one");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventFamily.register("vendor-two", "https://vendor-one.example/events/"));
        // of a specification
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventFamily.register("caep", "https://vendor.example/caep/"));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventFamily.register("mine", SsfEventFamily.CAEP.namespace()));
        // and what is no namespace: it ends where an event type begins
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventFamily.register("open", "https://vendor.example/events"));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventFamily.register("relative", "events/"));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventFamily.register("two words", "urn:x:"));
    }

    @Test
    void eventTypeIsOfTheFamilyWithTheLongerNamespace() {
        SsfEventFamily outer = SsfEventFamily.register("nested-outer", "https://nested.example/events/");
        SsfEventFamily inner = SsfEventFamily.register("nested-inner", "https://nested.example/events/billing/");
        assertThat(SsfEventFamily.of("https://nested.example/events/billing/paid")).isSameAs(inner);
        assertThat(SsfEventFamily.of("https://nested.example/events/other")).isSameAs(outer);
    }

    @Test
    void aNameIsAFamilyOrAnAliasAndNeverBoth() {
        // where a configuration names a family or an event type, a family of the name
        // of an event type would take what is said of the event type
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventFamily.register("caepsessionrevoked", "urn:example:unrelated:"))
            .withMessageContaining("alias of an event type");
        assertThat(SsfEventFamily.named("CaepSessionRevoked")).isNull();
        SsfEventTypes.registerAlias("AcmeTaken", "https://taken.example/events/taken");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventFamily.register("ACMETAKEN", "https://taken.example/other/"));

        SsfEventFamily.register("acme-first", "https://first.example/events/");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventTypes.registerAlias("Acme-First", "https://first.example/events/one"))
            .withMessageContaining("event family");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventTypes.registerAlias("caep", "https://first.example/events/two"));
        assertThat(SsfEventTypes.isAlias("Acme-First")).isFalse();
    }

    @Test
    void aFamilyIsNotNamedLikeAUri() {
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventFamily
            .register("https://schemas.openid.net/secevent/caep/event-type/session-revoked", "urn:example:other:"));
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventFamily.register("urn:x", "urn:example:x:"));
    }

    @Test
    void aNameIsAFamilyOrAnAliasAlsoWhereItsCaseIsNotTheOneOfLatinLetters() {
        // the dotted capital I is i for equalsIgnoreCase, by which an alias is found in
        // another case, and no i for the lower case of the whole name
        SsfEventFamily.register("risk", "urn:family:risk:");
        assertThat("R\u0130SK".equalsIgnoreCase("risk")).isTrue();
        assertThat(SsfEventFamily.named("R\u0130SK")).isSameAs(SsfEventFamily.named("risk"));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfEventTypes.registerAlias("R\u0130SK", "urn:vendor:incident"))
            .withMessageContaining("event family");
        // and the other way round
        SsfEventTypes.registerAlias("F\u0130LE", "urn:vendor:file-changed");
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventFamily.register("file", "urn:family:file:"))
            .withMessageContaining("alias");
    }

    @Test
    void namesOfTheFamiliesAreOnesTheyAreFoundBy() {
        // lower case of the dotted capital I is no name this family is found by
        SsfEventFamily dotted = SsfEventFamily.register("D\u0130SK", "urn:family:disk:");
        assertThat(SsfEventFamily.names()).contains("caep", "ssf", "D\u0130SK")
            .allSatisfy((name) -> assertThat(SsfEventFamily.named(name)).as(name).isNotNull());
        assertThat(SsfEventFamily.named("D\u0130SK")).isSameAs(dotted);
    }

    @Test
    void eventTypesOfAFamilyGetTheAliasesTheOnesOfTheSpecificationsHave() {
        // as the built-in ones are named
        assertThat(SsfEventFamily.CAEP.aliasOf("session-revoked")).isEqualTo("CaepSessionRevoked");
        assertThat(SsfEventFamily.SCIM.aliasOf("prov:create:full")).isEqualTo("ScimProvCreateFull");
        assertThat(SsfEventTypes.resolve(SsfEventFamily.RISC.aliasOf("account-disabled")))
            .isEqualTo(SsfEventTypes.RISC_ACCOUNT_DISABLED);

        SsfEventFamily family = SsfEventFamily.register("fleet-ops", "https://events.fleet.example/v1/")
            .registerEventTypes("vehicle-parked", "vehicle:moved");
        assertThat(family.eventType("vehicle-parked")).isEqualTo("https://events.fleet.example/v1/vehicle-parked");
        assertThat(family.aliasOf("vehicle-parked")).isEqualTo("FleetOpsVehicleParked");
        assertThat(SsfEventTypes.resolve("FleetOpsVehicleParked"))
            .isEqualTo("https://events.fleet.example/v1/vehicle-parked");
        assertThat(SsfEventTypes.resolve("FleetOpsVehicleMoved"))
            .isEqualTo("https://events.fleet.example/v1/vehicle:moved");
        assertThat(SsfEventTypes.eventTypes(family)).containsExactly("https://events.fleet.example/v1/vehicle-parked",
                "https://events.fleet.example/v1/vehicle:moved");
        // once more is the same, also with the separator in front and as the whole URI
        family.registerEventTypes("vehicle-parked", "/vehicle-parked",
                "https://events.fleet.example/v1/vehicle-parked");
        assertThat(family.eventType("/vehicle-parked")).isEqualTo("https://events.fleet.example/v1/vehicle-parked");
        assertThat(family.aliasOf("https://events.fleet.example/v1/vehicle-parked")).isEqualTo("FleetOpsVehicleParked");
        assertThat(SsfEventTypes.eventTypes(family)).hasSize(2);
        // an event type of another namespace is none of this family
        assertThatIllegalArgumentException()
            .isThrownBy(() -> family.registerEventTypes("https://events.other.example/v1/vehicle-parked"))
            .withMessageContaining("fleet-ops");
        assertThatIllegalArgumentException().isThrownBy(() -> family.registerEventTypes("/"));
        assertThatIllegalArgumentException().isThrownBy(() -> family.registerEventTypes("with space"));
        assertThatIllegalArgumentException().isThrownBy(() -> family.registerEventTypes(" "));
    }

    @Test
    void nameOfAFamilyStandsForItsEventTypesWhereSeveralAreListed() {
        SsfEventFamily family = SsfEventFamily.register("listed", "urn:example:listed:")
            .registerEventTypes("one", "two");
        assertThat(SsfEventTypes.resolveAll(List.of("CaepSessionRevoked", "LISTED", "urn:other:thing", "ListedOne")))
            .containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED, "urn:example:listed:one", "urn:example:listed:two",
                    "urn:other:thing");
        // a family of a specification is the event types easyssf has a constant for
        assertThat(SsfEventTypes.resolveAll(List.of("caep")))
            .containsExactlyElementsOf(SsfEventTypes.eventTypes(SsfEventFamily.CAEP));
        // a family nobody named event types of would be a list of nothing
        SsfEventFamily.register("listed-empty", "urn:example:listed-empty:");
        assertThatIllegalArgumentException().isThrownBy(() -> SsfEventTypes.resolveAll(List.of("listed-empty")))
            .withMessageContaining("listed-empty");
        assertThat(family.name()).isEqualTo("listed");
    }

    @Test
    void familyAliasesResolveBackToTheBuiltInEventTypes() {
        for (SsfEventFamily family : SsfEventFamily.values()) {
            if (family.isBuiltIn()) {
                for (String uri : SsfEventTypes.eventTypes(family)) {
                    assertThat(SsfEventTypes.resolve(family.aliasOf(uri))).as(uri).isEqualTo(uri);
                }
            }
        }
    }

    @Test
    void aMalformedEventTypeIsRefusedBeforeItsAliasIsRegistered() {
        SsfEventFamily family = SsfEventFamily.register("bad-uri-demo", "https://events.example.org/bad-uri-demo/");
        assertThatIllegalArgumentException().isThrownBy(() -> family.registerEventTypes("broken%zz"));
        assertThat(SsfEventTypes.isAlias("BadUriDemoBrokenZz")).isFalse();
        assertThat(family.eventType("value%20changed")).isEqualTo(family.namespace() + "value%20changed");
    }

    @Test
    void addingALanguageKeepsTheReasonsOfTheCallerUnchanged() {
        Map<String, String> original = new LinkedHashMap<>(Map.of("en", "Hello"));
        SsfGenericEvent event = SsfGenericEvent.builder("urn:example:localized")
            .members(Map.of("reason_user", original, "reason_admin", Map.of("en", "Done")))
            .reasonUser("fr", "Bonjour")
            .reasonAdmin("fr", "Fini")
            .build();
        assertThat(original).containsOnlyKeys("en");
        assertThat(event.payload()).containsEntry("reason_user", Map.of("en", "Hello", "fr", "Bonjour"))
            .containsEntry("reason_admin", Map.of("en", "Done", "fr", "Fini"));
    }

    @Test
    void eventWithoutAModelIsBuiltMemberByMember() {
        SsfGenericEvent event = SsfGenericEvent.builder("urn:example:built:thing-happened")
            .eventTimestamp(java.time.Instant.ofEpochSecond(1_700_000_000L, 999_000_000))
            .initiatingEntity(SsfInitiatingEntity.POLICY)
            .reasonAdmin("en", "Because")
            .reasonAdmin("de", "Darum")
            .reasonUser("en", "Sorry")
            .member("credential_type", "wit")
            .member("gone", "x")
            .member("gone", null)
            .members(java.util.Map.of("severity", "high"))
            .build();
        assertThat(event.eventType()).isEqualTo("urn:example:built:thing-happened");
        assertThat(event.payload()).containsEntry("event_timestamp", 1_700_000_000L)
            .containsEntry("initiating_entity", "policy")
            .containsEntry("reason_admin", java.util.Map.of("en", "Because", "de", "Darum"))
            .containsEntry("reason_user", java.util.Map.of("en", "Sorry"))
            .containsEntry("credential_type", "wit")
            .containsEntry("severity", "high")
            .doesNotContainKey("gone");
        // by an alias as well
        SsfEventTypes.registerAlias("BuiltThingHappened", "urn:example:built:thing-happened");
        assertThat(SsfGenericEvent.builder("BuiltThingHappened").build().eventType())
            .isEqualTo("urn:example:built:thing-happened");
    }

    /**
     * Where event types are listed by the application, a name that is none is refused: a
     * misspelled alias is no event type to ask a transmitter for, or to publish in the
     * metadata of one.
     */
    @Test
    void nameThatIsNoEventTypeIsRefusedWhereEventTypesAreListed() {
        for (String name : List.of("CaepSesionRevoked", "session-revoked", "Caep Session Revoked", "", " ")) {
            assertThatIllegalArgumentException().as(name)
                .isThrownBy(() -> SsfEventTypes.resolveAll(List.of("CaepSessionRevoked", name)))
                .withMessageContaining("is no event type");
        }
        // an alias in any case, a URI of the application and a family are what they were
        assertThat(SsfEventTypes
            .resolveAll(List.of("caepsessionrevoked", "https://events.example/own", "urn:example:own")))
            .containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED, "https://events.example/own", "urn:example:own");
        assertThat(SsfEventTypes.resolveAll(List.of("risc"))).isNotEmpty();
    }

    @Test
    void invalidAliasTargetCannotBeIncludedInAnEventList() {
        assertThatIllegalArgumentException().isThrownBy(() -> {
            SsfEventTypes.registerAlias("FleetVehicleStoppedCheck", "https://events.example/vehicle stopped");
            SsfEventTypes.resolveAll(List.of("fleetvehiclestoppedcheck"));
        });
    }

}
