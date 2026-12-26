package org.easyssf.transmitter;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.stream.SsfPushEndpointPolicy;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where a transmitter is willing to push: the rule of the library, the one that keeps it
 * out of its own network, and what an application adds.
 */
class SsfPushEndpointPolicyTests {

    private static final SsfTransmitterSettings SETTINGS = SsfTransmitterSettings.builder("https://transmitter.example")
        .insecurePushEndpointPatterns("http://localhost:8080/*")
        .build();

    private static final SsfPushEndpointPolicy.Context UNKNOWN = new SsfPushEndpointPolicy.Context(SETTINGS, "acme",
            Optional.empty());

    private static InetAddress address(String literal) {
        try {
            return InetAddress.getByName(literal);
        }
        catch (UnknownHostException ex) {
            throw new IllegalArgumentException(ex);
        }
    }

    @Test
    void addressThatIsNotPublicIsRefused() {
        SsfPushEndpointPolicy policy = SsfPushEndpointPolicy.publicAddressesOnly();
        for (String host : List.of("127.0.0.1", "127.8.8.8", "10.1.2.3", "172.16.0.1", "172.31.255.254", "192.168.1.1",
                "169.254.169.254", "100.64.0.1", "100.127.255.254", "0.0.0.0", "0.1.2.3", "224.0.0.1", "[::1]", "[::]",
                "[fe80::1]", "[fc00::1]", "[fd12:3456::1]", "[ff02::1]", "[::ffff:10.0.0.1]", "[::ffff:127.0.0.1]")) {
            assertThat(policy.refusal(URI.create("https://" + host + "/push"), UNKNOWN)).as(host)
                .contains("delivery.endpoint_url must not lead into a private network");
        }
    }

    @Test
    void hostThatLeadsToAnAddressThatIsNotPublicIsRefused() {
        Map<String, List<InetAddress>> names = Map.of("inside.example", List.of(address("10.0.0.5")),
                // one address of several is enough
                "both.example", List.of(address("93.184.216.34"), address("192.168.0.9")), "outside.example",
                List.of(address("93.184.216.34"), address("2606:2800:220:1::1")));
        SsfPushEndpointPolicy policy = SsfPushEndpointPolicy
            .publicAddressesOnly((host) -> names.getOrDefault(host, List.of()));
        assertThat(policy.refusal(URI.create("https://inside.example/push"), UNKNOWN)).isPresent();
        assertThat(policy.refusal(URI.create("https://both.example/push"), UNKNOWN)).isPresent();
        assertThat(policy.refusal(URI.create("https://outside.example/push"), UNKNOWN)).isEmpty();
        // nothing to call: the push fails by itself
        assertThat(policy.refusal(URI.create("https://unknown.example/push"), UNKNOWN)).isEmpty();
    }

    @Test
    void publicAddressIsPushedTo() {
        SsfPushEndpointPolicy policy = SsfPushEndpointPolicy.publicAddressesOnly();
        for (String host : List.of("93.184.216.34", "100.63.255.255", "100.128.0.1", "172.32.0.1", "11.0.0.1",
                "[2606:2800:220:1::1]", "[fb00::1]", "[fe00::1]")) {
            assertThat(policy.refusal(URI.create("https://" + host + "/push"), UNKNOWN)).as(host).isEmpty();
        }
    }

    @Test
    void ruleOfTheLibraryIsHttpsAndWhatTheRegistrationAllows() {
        SsfPushEndpointPolicy policy = SsfPushEndpointPolicy.standard();
        assertThat(policy.refusal(URI.create("http://receiver.example/push"), UNKNOWN))
            .contains("delivery.endpoint_url must be an https URL");
        assertThat(policy.refusal(URI.create("ftp://receiver.example/push"), UNKNOWN)).isPresent();
        SsfPushEndpointPolicy.Context known = new SsfPushEndpointPolicy.Context(SETTINGS, "acme", Optional
            .of(SsfReceiverRegistration.builder("acme").pushEndpointPatterns("https://receiver.example/*").build()));
        assertThat(policy.refusal(URI.create("https://evil.example/push"), known))
            .contains("delivery.endpoint_url is not one this receiver may use");

        assertThat(policy.refusal(URI.create("https://anywhere.example/push"), UNKNOWN)).isEmpty();
        assertThat(policy.refusal(URI.create("http://localhost:8080/push"), UNKNOWN)).isEmpty();
        assertThat(policy.refusal(URI.create("https://receiver.example/push"), known)).isEmpty();
    }

    @Test
    void policiesInARowRefuseWithTheReasonOfTheFirstThatRefuses() {
        SsfPushEndpointPolicy policy = SsfPushEndpointPolicy.standard()
            .and(SsfPushEndpointPolicy.publicAddressesOnly());
        assertThat(policy.refusal(URI.create("http://127.0.0.1/push"), UNKNOWN))
            .contains("delivery.endpoint_url must be an https URL");
        assertThat(policy.refusal(URI.create("https://127.0.0.1/push"), UNKNOWN))
            .contains("delivery.endpoint_url must not lead into a private network");
        assertThat(policy.refusal(URI.create("https://93.184.216.34/push"), UNKNOWN)).isEmpty();
    }

}
