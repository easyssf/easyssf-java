package org.easyssf.transmitter;

import java.util.List;

import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SsfReceiverAuthenticatorTests {

    private static final String ISSUER = "https://transmitter.example";

    private final SsfReceiverAuthenticator authenticator = SsfReceiverAuthenticator
        .anyOf(List.of(new FixedTokenSsfReceiverAuthenticator("one", "token-one"),
                new FixedTokenSsfReceiverAuthenticator("two", "token-two")));

    @Test
    void tokenOfNoReceiverIsRefused() {
        SsfReceiverAuthenticator.Result result = this.authenticator.authenticate(ISSUER, "Bearer token-three");
        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.refused()).isTrue();
    }

    @Test
    void receiverOfOneTransmitterIsUnknownAtAnother() {
        SsfReceiverAuthenticator tenants = SsfReceiverAuthenticator.anyOf(List.of(
                SsfReceiverAuthenticator.forIssuer("https://idp.example/one",
                        new FixedTokenSsfReceiverAuthenticator("receiver", "token-one")),
                SsfReceiverAuthenticator.forIssuer("https://idp.example/two",
                        new FixedTokenSsfReceiverAuthenticator("receiver", "token-two"))));
        assertThat(tenants.authenticate("https://idp.example/two", "Bearer token-one").refused()).isTrue();
        assertThat(tenants.authenticate("https://idp.example/three", "Bearer token-one").refused()).isTrue();
        assertThat(tenants.authenticate("https://idp.example/three", null).refused()).isFalse();
        assertThat(tenants.authenticate("https://idp.example/three", null).isAuthenticated()).isFalse();

        assertThat(tenants.authenticate("https://idp.example/one", "Bearer token-one").receiver())
            .isEqualTo("receiver");
        assertThat(tenants.authenticate("https://idp.example/two", "Bearer token-two").receiver())
            .isEqualTo("receiver");
    }

    @Test
    void requestWithoutCredentialsIsNotRefusedButChallenged() {
        SsfReceiverAuthenticator.Result result = this.authenticator.authenticate(ISSUER, null);
        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.refused()).isFalse();
    }

    @Test
    void nobodyIsAuthenticatedWithoutReceivers() {
        SsfReceiverAuthenticator none = SsfReceiverAuthenticator.anyOf(List.of());
        assertThat(none.authenticate(ISSUER, null).refused()).isFalse();
        assertThat(none.authenticate(ISSUER, "Bearer token-one").refused()).isTrue();
        assertThat(none.authenticate(ISSUER, "Bearer token-one").isAuthenticated()).isFalse();
    }

    @Test
    void everyReceiverIsKnownByItsToken() {
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer token-one").receiver()).isEqualTo("one");
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer token-two").receiver()).isEqualTo("two");
    }

    @Test
    void accessIsWhatTheAuthenticatorSaysAndEverythingByDefault() {
        assertThat(this.authenticator.authenticate(ISSUER, "Bearer token-one").access())
            .isEqualTo(SsfReceiverAccess.MANAGE);
        SsfReceiverAuthenticator reader = new FixedTokenSsfReceiverAuthenticator("reader", "token",
                SsfReceiverAccess.READ);
        SsfReceiverAuthenticator.Result result = reader.authenticate(ISSUER, "Bearer token");
        assertThat(result.allows(SsfReceiverAccess.READ)).isTrue();
        assertThat(result.allows(SsfReceiverAccess.MANAGE)).isFalse();
        assertThat(SsfReceiverAuthenticator.Result.of("known", SsfReceiverAccess.NONE).allows(SsfReceiverAccess.READ))
            .isFalse();
        assertThat(SsfReceiverAuthenticator.Result.rejected().allows(SsfReceiverAccess.READ)).isFalse();
    }

    @Test
    void requestKeepsItsCredentialsOutOfItsText() {
        SsfAuthenticationRequest request = SsfAuthenticationRequest.of(ISSUER, "Bearer token-one");
        assertThat(request.header("authorization")).isEqualTo("Bearer token-one");
        assertThat(request.toString()).doesNotContain("token-one");
    }

}
