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
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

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
        return authenticators(SsfOAuth2Settings.DEFAULTS, receivers);
    }

    private List<SsfReceiverAuthenticator> authenticators(SsfOAuth2Settings settings,
            SsfReceiverSettings... receivers) {
        return SsfOAuth2Receivers.authenticators(List.of(receivers), settings, this.registrations,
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

    /**
     * The issuer is known, and where its metadata is may not be called: another setting
     * than an issuer nobody names, so that an integration can say what to do about it.
     */
    @Test
    void clientOfAnAuthorizationServerWhoseMetadataMayNotBeCalledIsRefused() {
        assertThatExceptionOfType(SsfReceiverSettingsException.class)
            .isThrownBy(() -> authenticators(client("acme", "http://login.acme.example/realm").build()))
            .satisfies((ex) -> {
                assertThat(ex.setting()).isEqualTo(Setting.METADATA_URI);
                assertThat(ex.value()).isEqualTo("http://login.acme.example/realm");
            });
    }

    @Test
    void sameClientOfAnAuthorizationServerTwiceIsRefused() {
        assertRefused("second", Setting.CLIENT_ID, client("first", ACME).build(), client("second", ACME).build());
    }

    /**
     * Checked when the authenticators are put together and not with the first token,
     * where it would be a warning in the log and a 401 for the receiver.
     */
    /**
     * An issuer with user information is refused whatever is read of it: also where the
     * keys are named or the tokens are asked about, and the metadata of the issuer is not
     * read at all.
     */
    @Test
    void issuerWithUserInformationIsRefusedHoweverItsTokensAreChecked() {
        String issuer = "https://user:issuer-secret@login.acme.example";
        assertRefused("acme", Setting.ISSUER, client("acme", issuer).build());
        assertRefused("acme", Setting.ISSUER, client("acme", issuer).jwkSetUri(ACME + "/keys").build());
        assertRefused("acme", Setting.ISSUER,
                client("acme", issuer).introspection(introspection(ACME + "/introspect")).build());
    }

    @Test
    void jwkSetUriThatIsNotSecureOrNamedTwiceIsRefused() {
        assertRefused("acme", Setting.JWK_SET_URI,
                client("acme", ACME).jwkSetUri("http://login.acme.example/keys").build());
        assertRefused("acme", Setting.JWK_SET_URI, client("acme", ACME).jwkSetUri("not a url").build());
        // one authorization server has its keys in one place
        assertRefused("second", Setting.JWK_SET_URI, client("first", ACME).jwkSetUri(ACME + "/keys").build(),
                client("second", ACME).clientId("other-client").jwkSetUri(ACME + "/other-keys").build());
        assertThat(authenticators(client("first", ACME).jwkSetUri(ACME + "/keys").build(),
                client("second", ACME).clientId("other-client").jwkSetUri(ACME + "/keys").build(),
                client("third", ACME).clientId("third-client").build()))
            .hasSize(1);
    }

    /**
     * In development an authorization server is often reached without TLS, at a host name
     * of a container network. That is allowed where it is said, for the URLs that are
     * named and no others.
     */
    @Test
    void urlWithoutTlsIsCalledWhereThatIsAllowed() {
        SsfOAuth2Settings development = SsfOAuth2Settings.builder()
            .insecureUrlPatterns(List.of("http://keycloak:8080/*"))
            .build();
        SsfReceiverSettings keys = client("acme", "http://keycloak:8080/realms/acme")
            .jwkSetUri("http://keycloak:8080/realms/acme/keys")
            .build();
        SsfReceiverSettings asked = client("globex", "http://keycloak:8080/realms/globex")
            .introspection(introspection("http://keycloak:8080/realms/globex/introspect"))
            .build();
        assertRefused("acme", Setting.JWK_SET_URI, keys);
        assertRefused("globex", Setting.INTROSPECTION_URI, asked);
        assertThat(authenticators(development, keys, asked)).hasSize(2);
        // another host is not allowed with it
        assertThatExceptionOfType(SsfReceiverSettingsException.class).isThrownBy(() -> authenticators(development,
                client("acme", ACME).jwkSetUri("http://login.acme.example/keys").build()));

        assertThat(development.allowsUrl(java.net.URI.create("https://login.acme.example/keys"))).isTrue();
        assertThat(development.allowsUrl(java.net.URI.create("http://localhost:8080/keys"))).isTrue();
        assertThat(development.allowsUrl(java.net.URI.create("ftp://keycloak:8080/keys"))).isFalse();
        // never with user information, a password in a URL
        assertThat(development.allowsUrl(java.net.URI.create("https://user:pw0rd@login.acme.example/keys"))).isFalse();
        assertThat(development.allowsUrl(java.net.URI.create("http://user:pw0rd@localhost:8080/keys"))).isFalse();
        assertThat(development.allowsUrl(null)).isFalse();
        // a pattern for https would allow nothing that is not allowed
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfOAuth2Settings.builder().insecureUrlPatterns(List.of("https://keycloak/*")));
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

    @Test
    void metadataDiscoveryRequiresAnIssuerWithAHost() {
        // said of the issuer, and not as metadata that may not be called: no setting
        // for development puts it right
        assertThatExceptionOfType(SsfReceiverSettingsException.class)
            .isThrownBy(() -> authenticators(client("acme", "https:/login.acme.example/realm").build()))
            .satisfies((ex) -> {
                assertThat(ex.setting()).isEqualTo(Setting.ISSUER);
                // the value that was refused: an integration may have it from elsewhere
                assertThat(ex.value()).isEqualTo("https:/login.acme.example/realm");
            })
            .withMessageContaining("needs a host");
    }

    @Test
    void metadataDiscoveryRequiresAnIssuerWithoutQueryAndFragment() {
        // RFC 8414, section 2
        assertRefused("acme", Setting.ISSUER, client("acme", "https://login.acme.example/realm?tenant=1").build());
        assertRefused("acme", Setting.ISSUER, client("acme", "https://login.acme.example/realm#top").build());
    }

    @Test
    void issuerWhoseMetadataMayNotBeCalledIsStillSaidOfTheMetadata() {
        assertThatExceptionOfType(SsfReceiverSettingsException.class)
            .isThrownBy(() -> authenticators(client("acme", "http://login.acme.example/realm").build()))
            .satisfies((ex) -> {
                assertThat(ex.setting()).isEqualTo(Setting.METADATA_URI);
                assertThat(ex.value()).isEqualTo("http://login.acme.example/realm");
            });
    }

}
