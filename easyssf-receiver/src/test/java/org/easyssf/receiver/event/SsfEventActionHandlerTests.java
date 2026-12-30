package org.easyssf.receiver.event;

import java.util.LinkedHashMap;
import java.util.Map;

import org.easyssf.core.event.SsfEventTypes;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * What a configuration maps event types to, as an integration reads it.
 */
class SsfEventActionHandlerTests {

    @Test
    void keyThatIsNoEventTypeIsRefusedAndNamed() {
        Map<String, String> configured = Map.of("CaepSessionRevokd", "ignore");
        assertThatExceptionOfType(SsfEventActionHandler.UnknownEventTypeException.class)
            .isThrownBy(() -> SsfEventActionHandler.resolveActionNames(configured))
            .withMessageContaining("CaepSessionRevokd")
            .satisfies((ex) -> {
                assertThat(ex.eventType()).isEqualTo("CaepSessionRevokd");
                assertThat(ex.action()).isEqualTo("ignore");
            });
    }

    @Test
    void eventTypesAreByUriAndActionsInLowerCaseWithHyphens() {
        Map<String, String> configured = new LinkedHashMap<>();
        configured.put("CaepSessionRevoked", " LOGOUT_USER ");
        configured.put(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, "Lock-Account");
        configured.put("RiscAccountDisabled", " ");
        configured.put("RiscAccountEnabled", null);
        assertThat(SsfEventActionHandler.resolveActionNames(configured)).containsExactly(
                Map.entry(SsfEventTypes.CAEP_SESSION_REVOKED, "logout-user"),
                Map.entry(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, "lock-account"));
    }

    @Test
    void entryInAnotherCaseGoesBeforeTheOneThatWritesTheAliasAsItIs() {
        // as an environment variable has it, next to a default
        Map<String, String> configured = new LinkedHashMap<>();
        configured.put("caepsessionrevoked", "ignore");
        configured.put("CaepSessionRevoked", "terminate-session");
        assertThat(SsfEventActionHandler.resolveActionNames(configured))
            .containsExactly(Map.entry(SsfEventTypes.CAEP_SESSION_REVOKED, "ignore"));
        // and the later one of two that are written alike
        Map<String, String> uriAndAlias = new LinkedHashMap<>();
        uriAndAlias.put("CaepSessionRevoked", "terminate-session");
        uriAndAlias.put(SsfEventTypes.CAEP_SESSION_REVOKED, "log");
        assertThat(SsfEventActionHandler.resolveActionNames(uriAndAlias))
            .containsExactly(Map.entry(SsfEventTypes.CAEP_SESSION_REVOKED, "log"));
    }

    @Test
    void eventTypeKeepsThePlaceOfItsFirstEntryWhicheverEntrySaysWhatItDoes() {
        Map<String, String> configured = new LinkedHashMap<>();
        configured.put("caepsessionrevoked", "ignore");
        configured.put("RiscAccountDisabled", "logout-user");
        configured.put("urn:example:custom", "log");
        configured.put("CaepSessionRevoked", "terminate-session");
        assertThat(SsfEventActionHandler.resolveActionNames(configured)).containsExactly(
                Map.entry(SsfEventTypes.CAEP_SESSION_REVOKED, "ignore"),
                Map.entry(SsfEventTypes.RISC_ACCOUNT_DISABLED, "logout-user"), Map.entry("urn:example:custom", "log"));
        // and where the entry in another case comes later, as with a default before it
        Map<String, String> defaultFirst = new LinkedHashMap<>();
        defaultFirst.put("CaepSessionRevoked", "terminate-session");
        defaultFirst.put("RiscAccountDisabled", "logout-user");
        defaultFirst.put("caepsessionrevoked", "ignore");
        assertThat(SsfEventActionHandler.resolveActionNames(defaultFirst)).containsExactly(
                Map.entry(SsfEventTypes.CAEP_SESSION_REVOKED, "ignore"),
                Map.entry(SsfEventTypes.RISC_ACCOUNT_DISABLED, "logout-user"));
    }

}
