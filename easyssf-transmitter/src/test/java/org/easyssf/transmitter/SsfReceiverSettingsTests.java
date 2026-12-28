package org.easyssf.transmitter;

import java.util.List;

import org.easyssf.core.SsfProfile;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverSettings;
import org.easyssf.transmitter.receiver.SsfReceiverSettingsException;
import org.easyssf.transmitter.receiver.SsfReceiverSettingsException.Setting;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The receivers a configuration names: which of them are refused, how the others are
 * registered and which are known by a fixed token. The same for every framework that
 * reads them from its configuration.
 */
class SsfReceiverSettingsTests {

    private static final String ISSUER = "https://transmitter.example";

    private final SsfTransmitterSettings transmitter = SsfTransmitterSettings.builder(ISSUER).build();

    private final SsfReceiverRegistrationStore store = new InMemorySsfReceiverRegistrationStore();

    private static SsfReceiverSettings.Builder receiver(String name) {
        return SsfReceiverSettings.builder(SsfReceiverRegistration.builder(name).build());
    }

    private static void assertRefused(Setting setting, boolean authorizationServer, SsfReceiverSettings receiver) {
        assertThatExceptionOfType(SsfReceiverSettingsException.class)
            .isThrownBy(() -> SsfReceiverSettings.fixedTokenAuthenticators(List.of(receiver), authorizationServer))
            .satisfies((ex) -> {
                assertThat(ex.receiver()).isEqualTo(receiver.name());
                assertThat(ex.setting()).isEqualTo(setting);
            });
    }

    @Test
    void receiverWithoutAccessIsRefused() {
        assertRefused(Setting.ACCESS, false,
                SsfReceiverSettings
                    .builder(SsfReceiverRegistration.builder("acme").access(SsfReceiverAccess.NONE).build())
                    .accessToken("token")
                    .build());
    }

    @Test
    void receiverThatNothingKnowsIsRefused() {
        // no token, and no authorization server whose client it could be
        assertRefused(Setting.ACCESS_TOKEN, false, receiver("acme").build());
        assertRefused(Setting.ACCESS_TOKEN, false, receiver("acme").accessToken(" ").clientId("acme-client").build());
    }

    @Test
    void receiverWithATokenThatIsAClientAsWellIsRefused() {
        assertRefused(Setting.ACCESS_TOKEN, true,
                receiver("acme").accessToken("token").clientId("acme-client").build());
        assertRefused(Setting.ACCESS_TOKEN, false,
                receiver("acme").accessToken("token").clientOfAnotherAuthorizationServer(true).build());
    }

    /**
     * An application that authenticates its receivers itself never asks for the
     * authenticators of the ones with a token: what a receiver has to be like is checked
     * where it is registered as well.
     */
    @Test
    void receiverThatCannotBeIsNotRegisteredEither() {
        SsfReceiverSettings none = SsfReceiverSettings
            .builder(SsfReceiverRegistration.builder("acme").access(SsfReceiverAccess.NONE).build())
            .accessToken("token")
            .build();
        assertThatExceptionOfType(SsfReceiverSettingsException.class)
            .isThrownBy(() -> SsfReceiverSettings.register(this.store, this.transmitter, List.of(none)))
            .satisfies((ex) -> assertThat(ex.setting()).isEqualTo(Setting.ACCESS));
        SsfReceiverSettings both = receiver("globex").accessToken("token").clientId("globex-client").build();
        assertThatExceptionOfType(SsfReceiverSettingsException.class)
            .isThrownBy(() -> SsfReceiverSettings.register(this.store, this.transmitter, List.of(both)))
            .satisfies((ex) -> assertThat(ex.setting()).isEqualTo(Setting.ACCESS_TOKEN));
        assertThat(this.store.findByName(ISSUER, "acme")).isEmpty();
        assertThat(this.store.findByName(ISSUER, "globex")).isEmpty();
    }

    @Test
    void receiverOfAProfileTheTransmitterDoesNotSpeakIsRefused() {
        SsfReceiverSettings legacy = SsfReceiverSettings
            .builder(SsfReceiverRegistration.builder("legacy").profile(SsfProfile.SSE_CAEP).build())
            .accessToken("token")
            .build();
        assertThatExceptionOfType(SsfReceiverSettingsException.class)
            .isThrownBy(() -> SsfReceiverSettings.register(this.store, this.transmitter, List.of(legacy)))
            .satisfies((ex) -> assertThat(ex.setting()).isEqualTo(Setting.PROFILE));
        assertThat(this.store.findByName(ISSUER, "legacy")).isEmpty();
    }

    @Test
    void twoReceiversThatAreTheSameClientAreRefused() {
        assertThatExceptionOfType(SsfReceiverSettingsException.class)
            .isThrownBy(() -> SsfReceiverSettings.register(this.store, this.transmitter, List
                .of(receiver("acme").clientId("shared").build(), receiver("globex").clientId("shared").build())))
            .satisfies((ex) -> {
                assertThat(ex.receiver()).isEqualTo("globex");
                assertThat(ex.setting()).isEqualTo(Setting.CLIENT_ID);
            });
    }

    @Test
    void receiversWithATokenAreKnownByItAndClientsAreLeftToTheirAuthorizationServer() {
        List<SsfReceiverSettings> receivers = List.of(receiver("fixed").accessToken("fixed-token").build(),
                SsfReceiverSettings
                    .builder(SsfReceiverRegistration.builder("reader").access(SsfReceiverAccess.READ).build())
                    .accessToken("reader-token")
                    .build(),
                receiver("client").build(),
                receiver("foreign").clientId("ssf-client").clientOfAnotherAuthorizationServer(true).build());
        List<SsfReceiverAuthenticator> known = SsfReceiverSettings.fixedTokenAuthenticators(receivers, true);
        assertThat(known).hasSize(2);
        SsfReceiverAuthenticator authenticator = SsfReceiverAuthenticator.anyOf(known);
        assertThat(authenticator.authenticate(ISSUER, "Bearer fixed-token").receiver()).isEqualTo("fixed");
        SsfReceiverAuthenticator.Result reader = authenticator.authenticate(ISSUER, "Bearer reader-token");
        assertThat(reader.receiver()).isEqualTo("reader");
        assertThat(reader.access()).isEqualTo(SsfReceiverAccess.READ);
        assertThat(authenticator.authenticate(ISSUER, "Bearer another").isAuthenticated()).isFalse();
        // the token is a secret
        assertThat(receivers.get(0).toString()).doesNotContain("fixed-token");
    }

    @Test
    void clientOfTheApplicationIsFoundByItsClientAndOneOfAnotherAuthorizationServerIsNot() {
        SsfReceiverSettings.register(this.store, this.transmitter,
                List.of(receiver("fixed").accessToken("token").build(), receiver("named").build(),
                        receiver("other").clientId("other-client").build(),
                        receiver("foreign").clientId("ssf-client").clientOfAnotherAuthorizationServer(true).build()));
        assertThat(this.store.findByName(ISSUER, "fixed")).get()
            .satisfies((registration) -> assertThat(registration.clientId()).isEmpty());
        // the name of a receiver is the identifier of its client, unless it names another
        assertThat(this.store.findByClientId(ISSUER, "named")).get()
            .satisfies((registration) -> assertThat(registration.name()).isEqualTo("named"));
        assertThat(this.store.findByClientId(ISSUER, "other-client")).get()
            .satisfies((registration) -> assertThat(registration.name()).isEqualTo("other"));
        // unique at its authorization server only
        assertThat(this.store.findByClientId(ISSUER, "ssf-client")).isEmpty();
        assertThat(this.store.findByName(ISSUER, "foreign")).isPresent();
    }

}
