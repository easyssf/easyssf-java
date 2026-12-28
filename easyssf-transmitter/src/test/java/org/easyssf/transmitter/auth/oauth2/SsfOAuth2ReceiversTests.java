package org.easyssf.transmitter.auth.oauth2;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.oauth2.HttpSsfTokenIntrospector.ClientAuthentication;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverSettings;
import org.easyssf.transmitter.receiver.SsfReceiverSettings.Introspection;
import org.easyssf.transmitter.receiver.SsfReceiverSettingsException;
import org.easyssf.transmitter.receiver.SsfReceiverSettingsException.Setting;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The receivers of a configuration that are clients of other authorization servers: what
 * a configuration may not say, and which receiver is known by what. The same for every
 * framework that reads them from its configuration.
 */
class SsfOAuth2ReceiversTests {

    private static final String TRANSMITTER = "https://transmitter.example";

    private static final String ACME = "https://login.acme.example";

    private static final String GLOBEX = "https://login.globex.example";

    private final SsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();

    /** the issuers a verifier was asked for, with the JWK Set URI it was given */
    private final List<String> verifiersAskedFor = new ArrayList<>();

    /** the introspection endpoints that were called */
    private final List<String> introspected = new ArrayList<>();

    private final SsfHttpClient httpClient = (request) -> {
        this.introspected.add(request.uri().toString());
        return new SsfHttpResponse(200, Map.of(),
                "{\"active\":true,\"iss\":\"" + GLOBEX
                        + "\",\"client_id\":\"ssf-client\",\"sub\":\"ssf-client\",\"scope\":\"ssf.read\",\"aud\":\""
                        + TRANSMITTER + "\"}");
    };

    private static SsfReceiverSettings.Builder client(String name, String issuer) {
        return SsfReceiverSettings.builder(SsfReceiverRegistration.builder(name).build())
            .clientId("ssf-client")
            .authorizationServer(issuer);
    }

    private static Introspection introspection(String uri) {
        return new Introspection(uri, "transmitter", "secret", null, null);
    }

    private List<SsfReceiverAuthenticator> authenticators(SsfReceiverSettings... receivers) {
        return SsfOAuth2Receivers.authenticators(List.of(receivers), SsfOAuth2Settings.DEFAULTS, this.registrations,
                (issuer, jwkSetUri) -> {
                    this.verifiersAskedFor.add(issuer + " " + jwkSetUri);
                    return (token) -> Map.of("iss", issuer, "aud", TRANSMITTER, "client_id", "ssf-client", "sub",
                            "ssf-client", "scope", "ssf.manage");
                }, this.httpClient, null);
    }

    private void assertRefused(String receiver, Setting setting, SsfReceiverSettings... receivers) {
        assertThatExceptionOfType(SsfReceiverSettingsException.class).isThrownBy(() -> authenticators(receivers))
            .satisfies((ex) -> {
                assertThat(ex.receiver()).isEqualTo(receiver);
                assertThat(ex.setting()).isEqualTo(setting);
            });
    }

    @Test
    void clientOfAnAuthorizationServerNobodyNamesIsRefused() {
        assertRefused("acme", Setting.ISSUER,
                SsfReceiverSettings.builder(SsfReceiverRegistration.builder("acme").build())
                    .clientOfAnotherAuthorizationServer(true)
                    .build());
    }

    @Test
    void sameClientOfAnAuthorizationServerTwiceIsRefused() {
        assertRefused("second", Setting.CLIENT_ID, client("first", ACME).build(), client("second", ACME).build());
    }

    @Test
    void introspectionForAReceiverThatIsNoClientOfAnotherAuthorizationServerIsRefused() {
        assertRefused("fixed", Setting.INTROSPECTION,
                SsfReceiverSettings.builder(SsfReceiverRegistration.builder("fixed").build())
                    .accessToken("token")
                    .introspection(introspection(ACME + "/introspect"))
                    .build());
        assertRefused("own", Setting.INTROSPECTION,
                SsfReceiverSettings.builder(SsfReceiverRegistration.builder("own").build())
                    .introspection(introspection(ACME + "/introspect"))
                    .build());
    }

    @Test
    void introspectionEndpointThatIsNotSecureOrHasNoClientIsRefused() {
        // RFC 7662, section 4: the token and the secret of the client go there
        assertRefused("acme", Setting.INTROSPECTION_URI,
                client("acme", ACME).introspection(introspection("http://login.acme.example/introspect")).build());
        assertRefused("acme", Setting.INTROSPECTION_URI,
                client("acme", ACME).introspection(introspection(null)).build());
        assertRefused("acme", Setting.INTROSPECTION_URI,
                client("acme", ACME).introspection(introspection("not a url")).build());
        assertRefused("acme", Setting.INTROSPECTION_CLIENT_ID,
                client("acme", ACME).introspection(new Introspection(ACME + "/introspect", " ", "secret", null, null))
                    .build());
        assertRefused("acme", Setting.INTROSPECTION_CLIENT_SECRET,
                client("acme", ACME)
                    .introspection(new Introspection(ACME + "/introspect", "transmitter", null, null, null))
                    .build());
        // RFC 7518, section 3.2: the secret is the key of HS256
        assertRefused("acme", Setting.INTROSPECTION_CLIENT_SECRET,
                client("acme", ACME)
                    .introspection(new Introspection(ACME + "/introspect", "transmitter", "short",
                            ClientAuthentication.CLIENT_SECRET_JWT, null))
                    .build());
    }

    @Test
    void twoWaysToAskOneAuthorizationServerAreRefused() {
        assertRefused("second", Setting.INTROSPECTION_URI,
                client("first", ACME).introspection(introspection(ACME + "/introspect")).build(),
                client("second", ACME).clientId("other-client").introspection(introspection(ACME + "/other")).build());
    }

    @Test
    void twoAuthorizationServersToAskAreRefused() {
        // an opaque token does not say whose it is, and would be shown to both
        assertRefused(null, Setting.INTROSPECTION,
                client("acme", ACME).introspection(introspection(ACME + "/introspect")).build(),
                client("globex", GLOBEX).introspection(introspection(GLOBEX + "/introspect")).build());
    }

    @Test
    void receiversWithATokenAndClientsOfTheApplicationAreLeftToOthers() {
        assertThat(authenticators(SsfReceiverSettings.builder(SsfReceiverRegistration.builder("fixed").build())
            .accessToken("token")
            .build(), SsfReceiverSettings.builder(SsfReceiverRegistration.builder("own").build()).build())).isEmpty();
    }

    @Test
    void receiverIsKnownByAVerifiedTokenOrByWhatItsAuthorizationServerSays() {
        List<SsfReceiverAuthenticator> authenticators = authenticators(
                client("acme", ACME).jwkSetUri(ACME + "/keys").build(),
                SsfReceiverSettings
                    .builder(SsfReceiverRegistration.builder("globex").access(SsfReceiverAccess.READ).build())
                    .clientId("ssf-client")
                    .authorizationServer(GLOBEX)
                    .introspection(introspection(GLOBEX + "/introspect"))
                    .build());
        assertThat(authenticators).hasSize(2);
        SsfReceiverAuthenticator authenticator = SsfReceiverAuthenticator.anyOf(authenticators);
        SsfTransmitterSettings transmitter = SsfTransmitterSettings.builder(TRANSMITTER).build();

        // a JWT of acme: verified here, with the keys that were named
        String jwt = new com.nimbusds.jwt.PlainJWT(new com.nimbusds.jwt.JWTClaimsSet.Builder().issuer(ACME).build())
            .serialize();
        SsfReceiverAuthenticator.Result acme = authenticator.authenticate(transmitter.issuer(), "Bearer " + jwt);
        assertThat(acme.receiver()).isEqualTo("acme");
        assertThat(acme.access()).isEqualTo(SsfReceiverAccess.MANAGE);
        assertThat(this.verifiersAskedFor).containsExactly(ACME + " " + ACME + "/keys");
        assertThat(this.introspected).isEmpty();

        // an opaque token: globex is asked, and nobody else
        SsfReceiverAuthenticator.Result globex = authenticator.authenticate(transmitter.issuer(), "Bearer opaque");
        assertThat(globex.receiver()).isEqualTo("globex");
        assertThat(globex.access()).isEqualTo(SsfReceiverAccess.READ);
        assertThat(this.introspected).containsExactly(GLOBEX + "/introspect");
    }

}
