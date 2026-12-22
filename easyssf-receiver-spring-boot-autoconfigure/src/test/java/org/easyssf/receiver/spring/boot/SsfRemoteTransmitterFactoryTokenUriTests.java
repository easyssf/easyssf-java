package org.easyssf.receiver.spring.boot;

import java.net.URI;

import org.easyssf.receiver.http.SsfHttpClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The token endpoint receives the client secret or assertion, so
 * {@link SsfRemoteTransmitterFactory} holds it to the URI policy of the transmitter.
 */
class SsfRemoteTransmitterFactoryTokenUriTests {

    /** no token is requested, the provider is only built */
    private static final SsfHttpClient http = (request) -> null;

    @Test
    void refusesATokenEndpointWithoutTlsUnlessInsecureHttpIsAllowed() {
        SsfRemoteTransmitterProperties properties = properties("http://idp.internal/token");
        assertThatExceptionOfType(InvalidConfigurationPropertyValueException.class)
            .isThrownBy(() -> SsfRemoteTransmitterFactory.tokenProvider("default", properties, http))
            .withMessageContaining("easyssf.receiver.oauth2.token-uri")
            .withMessageContaining("must use https");

        properties.setAllowInsecureHttp(true);
        assertThat(SsfRemoteTransmitterFactory.tokenProvider("default", properties, http)).isNotNull();
    }

    @Test
    void acceptsATokenEndpointWithTlsOrOnTheLoopbackInterface() {
        for (String tokenUri : new String[] { "https://idp.example/token", "http://127.0.0.1:8080/token" }) {
            assertThat(SsfRemoteTransmitterFactory.tokenProvider("default", properties(tokenUri), http)).isNotNull();
        }
    }

    private static SsfRemoteTransmitterProperties properties(String tokenUri) {
        SsfRemoteTransmitterProperties properties = new SsfRemoteTransmitterProperties();
        properties.setTransmitterIssuer("https://idp.example");
        properties.getOauth2().setTokenUri(URI.create(tokenUri));
        properties.getOauth2().setClientId("receiver");
        properties.getOauth2().setClientSecret("secret");
        return properties;
    }

}
