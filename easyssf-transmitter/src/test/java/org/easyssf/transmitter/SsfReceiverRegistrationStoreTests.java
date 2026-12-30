package org.easyssf.transmitter;

import java.net.URI;
import java.util.List;
import java.util.Set;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.SsfProfile;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SsfReceiverRegistrationStoreTests {

    private static final String ONE = "https://idp.example/tenants/one";

    private static final String TWO = "https://idp.example/tenants/two";

    private final SsfReceiverRegistrationStore store = new InMemorySsfReceiverRegistrationStore();

    @Test
    void clientIsOneReceiverOfATransmitter() {
        this.store.save(ONE, SsfReceiverRegistration.builder("acme").clientId("client-1").build());
        assertThatIllegalArgumentException().isThrownBy(
                () -> this.store.save(ONE, SsfReceiverRegistration.builder("other").clientId("client-1").build()));
        assertThat(this.store.findByName(ONE, "other")).isEmpty();
        // the receiver itself may be saved again, and another transmitter has clients of
        // its own
        this.store.save(ONE, SsfReceiverRegistration.builder("acme").clientId("client-1").description("again").build());
        this.store.save(TWO, SsfReceiverRegistration.builder("other").clientId("client-1").build());
    }

    @Test
    void pushEndpointThatFitsNoPatternIsNotAllowed() {
        SsfReceiverRegistration registration = SsfReceiverRegistration.builder("acme")
            .pushEndpointPatterns("https://receiver.example/ssf/*", "https://other.example:8443/push?tenant=1")
            .build();
        for (String endpoint : List.of(
                // another host, also one that begins like the one that is allowed
                "https://evil.example/ssf/push", "https://receiver.example.evil.example/ssf/push",
                "https://receiver.example@evil.example/ssf/push",
                // another scheme, another port
                "http://receiver.example/ssf/push", "https://receiver.example:8443/ssf/push",
                // another path, also one that only looks like it is below
                "https://receiver.example/other", "https://receiver.example/ssf", "https://receiver.example/ssfx/push",
                "https://receiver.example/ssf/../admin", "https://receiver.example/ssf/%2e%2e/admin",
                "https://receiver.example/ssf/%2E%2E/admin", "https://receiver.example/ssf/./push",
                // a dot at the end, and a backslash that some take for a slash
                "https://receiver.example/ssf/.", "https://receiver.example/ssf/push/.",
                "https://receiver.example/ssf/..%5cadmin", "https://receiver.example/ssf/%5C..%5Cadmin",
                // the exact one, changed
                "https://other.example:8443/push", "https://other.example:8443/push?tenant=2",
                "https://other.example:8443/push/more?tenant=1", "https://other.example/push?tenant=1")) {
            assertThat(registration.allowsPushEndpoint(URI.create(endpoint))).as(endpoint).isFalse();
        }
    }

    @Test
    void patternIsAUrlWithAtMostOneStarAtItsEnd() {
        for (String pattern : List.of("*", "https://*.example/push", "https://receiver.example*",
                "https://receiver.example/*/push", "receiver.example/push", "/push", "https://receiver.example",
                "https://user@receiver.example/push", "https://receiver.example/push#here",
                // a prefix is the path an endpoint begins with, which has no query
                "https://receiver.example/push?tenant=*", "https://receiver.example/push?*", "")) {
            assertThatIllegalArgumentException().as(pattern)
                .isThrownBy(() -> SsfReceiverRegistration.builder("acme").pushEndpointPatterns(pattern));
        }
    }

    @Test
    void refusesPatternsThatCannotMatchAnEndpoint() {
        for (String pattern : List.of("https://receiver.example/ssf/.", "https://receiver.example/ssf/a%5Cb",
                "https://receiver.example/ssf/a%5cb*")) {
            assertThatIllegalArgumentException().as(pattern)
                .isThrownBy(() -> SsfReceiverRegistration.builder("acme").pushEndpointPatterns(pattern));
        }
        assertThat(SsfReceiverRegistration.builder("acme")
            .pushEndpointPatterns("https://receiver.example/.*")
            .build()
            .allowsPushEndpoint(URI.create("https://receiver.example/.well-known/push"))).isTrue();
    }

    @Test
    void pushEndpointThatFitsAPatternIsAllowed() {
        SsfReceiverRegistration registration = SsfReceiverRegistration.builder("acme")
            .pushEndpointPatterns("https://receiver.example/ssf/*", "https://other.example:8443/push?tenant=1")
            .build();
        for (String endpoint : List.of("https://receiver.example/ssf/push", "https://RECEIVER.example/ssf/push",
                "https://receiver.example:443/ssf/a/b?c=d", "https://receiver.example/ssf/",
                "https://other.example:8443/push?tenant=1")) {
            assertThat(registration.allowsPushEndpoint(URI.create(endpoint))).as(endpoint).isTrue();
        }
        // and without patterns, wherever the receiver says
        assertThat(SsfReceiverRegistration.builder("acme")
            .build()
            .allowsPushEndpoint(URI.create("https://anywhere.example/push"))).isTrue();
        assertThat(registration.profile()).isEqualTo(SsfProfile.SSF_1_0);
    }

    @Test
    void registrationOfOneTransmitterIsNotFoundAtAnother() {
        this.store.save(ONE, SsfReceiverRegistration.builder("acme").clientId("client-1").build());
        assertThat(this.store.findByName(TWO, "acme")).isEmpty();
        assertThat(this.store.findByClientId(TWO, "client-1")).isEmpty();
        assertThat(this.store.findAll(TWO)).isEmpty();
        assertThat(this.store.delete(TWO, "acme")).isFalse();
        assertThat(this.store.findByName(ONE, "acme")).isPresent();
    }

    @Test
    void registrationIsFoundByNameAndByClient() {
        this.store.save(ONE, SsfReceiverRegistration.builder("acme").clientId("client-1").build());
        this.store.save(ONE, SsfReceiverRegistration.builder("fixed").build());
        assertThat(this.store.findByClientId(ONE, "client-1")).map(SsfReceiverRegistration::name).hasValue("acme");
        assertThat(this.store.findByClientId(ONE, "fixed")).isEmpty();
        assertThat(this.store.findByClientId(ONE, null)).isEmpty();
        assertThat(this.store.findAll(ONE)).extracting(SsfReceiverRegistration::name).containsExactly("acme", "fixed");
        assertThat(this.store.delete(ONE, "acme")).isTrue();
        assertThat(this.store.findByClientId(ONE, "client-1")).isEmpty();
    }

    @Test
    void registrationSaysWhatOfTheTransmitterTheReceiverMayHave() {
        List<String> supported = List.of(SsfEventTypes.CAEP_SESSION_REVOKED, SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        Set<SsfDeliveryMethod> offered = Set.of(SsfDeliveryMethod.PUSH, SsfDeliveryMethod.POLL);

        SsfReceiverRegistration everything = SsfReceiverRegistration.builder("acme").build();
        assertThat(everything.eventsOutOf(supported)).isEqualTo(supported);
        assertThat(everything.deliveryMethodsOutOf(offered)).isEqualTo(offered);
        assertThat(everything.access()).isEqualTo(SsfReceiverAccess.MANAGE);
        assertThat(everything.audience()).isEmpty();

        SsfReceiverRegistration limited = everything.toBuilder()
            // an alias, and an event the transmitter does not have
            .events("CaepCredentialChange", "RiscAccountDisabled")
            .deliveryMethods(SsfDeliveryMethod.POLL)
            .access(SsfReceiverAccess.READ)
            .build();
        assertThat(limited.eventsOutOf(supported)).containsExactly(SsfEventTypes.CAEP_CREDENTIAL_CHANGE);
        assertThat(limited.deliveryMethodsOutOf(offered)).containsExactly(SsfDeliveryMethod.POLL);
        assertThat(limited.deliveryMethodsOutOf(Set.of(SsfDeliveryMethod.PUSH))).isEmpty();
        // no events at all is something else than no limit
        assertThat(everything.toBuilder().events().build().eventsOutOf(supported)).isEmpty();
    }

}
