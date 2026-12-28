package org.easyssf.receiver.spring.boot;

import java.util.LinkedHashMap;
import java.util.Map;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties.OidcClient.SessionAction;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which events end local sessions, as the properties of an OIDC client say it.
 */
class SsfReceiverOidcClientPropertiesTests {

    private static final String SESSION_REVOKED = SsfEventTypes.resolve("CaepSessionRevoked");

    private static final String CREDENTIAL_CHANGE = SsfEventTypes.resolve("CaepCredentialChange");

    private static SsfReceiverProperties.OidcClient bind(String... pairs) {
        Map<String, String> properties = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            properties.put("easyssf.receiver.oidc-client." + pairs[i], pairs[i + 1]);
        }
        return new Binder(new MapConfigurationPropertySource(properties))
            .bindOrCreate("easyssf.receiver", SsfReceiverProperties.class)
            .getOidcClient();
    }

    @Test
    void sessionRevokedEndsItsSessionAndCredentialChangeLogsTheUserOutByDefault() {
        assertThat(bind().resolvedEventActions()).containsExactly(Map.entry(SESSION_REVOKED, "terminate-session"),
                Map.entry(CREDENTIAL_CHANGE, "logout-user"));
        assertThat(SessionAction.TERMINATE_SESSION.actionName()).isEqualTo("terminate-session");
    }

    @Test
    void eventsAreMappedToActionsNextToTheDefaults() {
        SsfReceiverProperties.OidcClient oidcClient = bind("event-actions.ScimProvDeactivate", "logout-user",
                "event-actions.[https://events.example/account-locked]", "lock-account",
                "event-actions.CaepTokenClaimsChange", "LOG");
        assertThat(oidcClient.resolvedEventActions()).containsOnly(Map.entry(SESSION_REVOKED, "terminate-session"),
                Map.entry(CREDENTIAL_CHANGE, "logout-user"),
                Map.entry(SsfEventTypes.resolve("ScimProvDeactivate"), "logout-user"),
                // an action of the application, by the name it has
                Map.entry("https://events.example/account-locked", "lock-account"),
                Map.entry(SsfEventTypes.resolve("CaepTokenClaimsChange"), "log"));
    }

    @Test
    void defaultIsTakenAwayOrGivenAnotherAction() {
        SsfReceiverProperties.OidcClient oidcClient = bind("event-actions.CaepCredentialChange", "ignore",
                "event-actions.CaepSessionRevoked", "logout-user");
        assertThat(oidcClient.resolvedEventActions()).containsExactly(Map.entry(SESSION_REVOKED, "logout-user"));
        // by its URI as well as by its alias
        assertThat(bind("event-actions.[" + CREDENTIAL_CHANGE + "]", "ignore").resolvedEventActions())
            .containsExactly(Map.entry(SESSION_REVOKED, "terminate-session"));
    }

    /**
     * Until 0.9.0 an event type of both lists ended the sessions its subject names and
     * all sessions of the user, the second of which is the stronger: a configuration of
     * then does not end fewer sessions now.
     */
    @Test
    void listOfSessionEventsDoesNotTakeTheLogoutOfTheUserAwayFromAnEvent() {
        // credential change is in the list of 0.9.0's defaults that log the user out
        assertThat(bind("session-event-types", "CaepSessionRevoked,CaepCredentialChange").resolvedEventActions())
            .containsOnly(Map.entry(SESSION_REVOKED, "terminate-session"), Map.entry(CREDENTIAL_CHANGE, "logout-user"));
        // in both lists
        assertThat(bind("session-event-types", "CaepSessionRevoked,CaepCredentialChange", "user-event-types",
                "CaepSessionRevoked")
            .resolvedEventActions())
            .containsOnly(Map.entry(SESSION_REVOKED, "logout-user"), Map.entry(CREDENTIAL_CHANGE, "terminate-session"));
        // an action that is not as strong is replaced, as the list says
        assertThat(bind("session-event-types", "CaepTokenClaimsChange", "event-actions.CaepTokenClaimsChange", "log")
            .resolvedEventActions())
            .containsOnly(Map.entry(SsfEventTypes.resolve("CaepTokenClaimsChange"), "terminate-session"),
                    Map.entry(CREDENTIAL_CHANGE, "logout-user"));
        // ending one session for such an event is said with its action
        assertThat(bind("event-actions.CaepCredentialChange", "terminate-session").resolvedEventActions()).containsOnly(
                Map.entry(SESSION_REVOKED, "terminate-session"), Map.entry(CREDENTIAL_CHANGE, "terminate-session"));
    }

    @Test
    void listsThatWereThereBeforeStillSayWhichEventsHaveTheirAction() {
        SsfReceiverProperties.OidcClient oidcClient = bind("user-event-types", "CaepCredentialChange,ScimProvDelete");
        // the other action goes by the mapping
        assertThat(oidcClient.resolvedEventActions()).containsOnly(Map.entry(SESSION_REVOKED, "terminate-session"),
                Map.entry(CREDENTIAL_CHANGE, "logout-user"),
                Map.entry(SsfEventTypes.resolve("ScimProvDelete"), "logout-user"));
        // an empty list is a list: no event logs a user out
        assertThat(bind("user-event-types", "").resolvedEventActions())
            .containsExactly(Map.entry(SESSION_REVOKED, "terminate-session"));
    }

}
