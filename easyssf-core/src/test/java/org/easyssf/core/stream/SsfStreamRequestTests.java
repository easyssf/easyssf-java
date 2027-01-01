package org.easyssf.core.stream;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SsfEventFamily;
import org.easyssf.core.event.SsfEventTypes;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SsfStreamRequestTests {

    private static final URI PUSH_ENDPOINT = URI.create("https://receiver.example/push");

    private static final Map<String, Object> PUSH = Map.of("method", SsfDeliveryMethod.PUSH.uri(), "endpoint_url",
            PUSH_ENDPOINT.toString());

    private static void assertRefused(Map<String, Object> claims, String member) {
        assertThatExceptionOfType(SsfStreamRequestException.class).isThrownBy(() -> SsfStreamRequest.parse(claims))
            .satisfies((ex) -> assertThat(ex.getMember()).isEqualTo(member))
            .withMessageStartingWith(member + " ");
    }

    @Test
    void parseRefusesMembersOfTheWrongType() {
        assertRefused(Map.of("delivery", "poll"), "delivery");
        assertRefused(Map.of("delivery", Map.of()), "delivery.method");
        assertRefused(Map.of("delivery", Map.of("method", 8936)), "delivery.method");
        assertRefused(Map.of("events_requested", "CaepSessionRevoked"), "events_requested");
        assertRefused(Map.of("events_requested", List.of("CaepSessionRevoked", 1)), "events_requested");
        assertRefused(Map.of("description", 1), "description");
    }

    @Test
    void parseRefusesAPushDeliveryWithoutAnAbsoluteEndpoint() {
        String push = SsfDeliveryMethod.PUSH.uri();
        assertRefused(Map.of("delivery", Map.of("method", push)), "delivery.endpoint_url");
        for (Object endpoint : List.of("", "receiver.example/push", "/push", "https://", "not a url", 1)) {
            assertRefused(Map.of("delivery", Map.of("method", push, "endpoint_url", endpoint)),
                    "delivery.endpoint_url");
        }
        assertRefused(Map.of("delivery", Map.of("method", push, "endpoint_url", PUSH_ENDPOINT.toString(),
                "authorization_header", List.of("Bearer secret"))), "delivery.authorization_header");
    }

    @Test
    void parseDoesNotLookAtWhatTheTransmitterSupplies() {
        SsfStreamRequest request = SsfStreamRequest
            .parse(Map.of("stream_id", 1, "iss", List.of(), "events_delivered", "all", "delivery", PUSH));
        assertThat(request.claims()).containsOnlyKeys("delivery");
    }

    @Test
    void parseKeepsADeliveryMethodItDoesNotKnow() {
        SsfStreamDelivery delivery = SsfStreamRequest.parse(Map.of("delivery", Map.of("method", "urn:example:other")))
            .delivery()
            .orElseThrow();
        assertThat(delivery.method()).isEqualTo("urn:example:other");
        assertThat(delivery.deliveryMethod()).isNull();
        assertThat(delivery.isPush()).isFalse();
        assertThat(delivery.isPoll()).isFalse();
    }

    @Test
    void whatIsNotNamedIsNotTheSameAsEmpty() {
        SsfStreamRequest empty = SsfStreamRequest.parse(Map.of());
        assertThat(empty.delivery()).isEmpty();
        assertThat(empty.eventsRequested()).isEmpty();
        assertThat(empty.description()).isEmpty();
        assertThat(empty.claims()).isEmpty();

        SsfStreamRequest none = SsfStreamRequest.parse(Map.of("events_requested", List.of()));
        assertThat(none.eventsRequested()).contains(List.of());
        assertThat(none.claims()).containsOnlyKeys("events_requested");
    }

    @Test
    void factoriesBuildWhatAReceiverSends() {
        SsfStreamRequest push = SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer secret",
                List.of("CaepSessionRevoked", SsfEventTypes.CAEP_SESSION_REVOKED), "test");
        Map<String, Object> delivery = new LinkedHashMap<>(PUSH);
        delivery.put("authorization_header", "Bearer secret");
        assertThat(push.claims()).isEqualTo(Map.of("delivery", delivery, "events_requested",
                List.of(SsfEventTypes.CAEP_SESSION_REVOKED), "description", "test"));
        assertThat(SsfStreamRequest.parse(push.claims())).isEqualTo(push);

        SsfStreamRequest poll = SsfStreamRequest.poll(List.of("RiscAccountDisabled"), null);
        assertThat(poll.claims()).isEqualTo(Map.of("delivery", Map.of("method", SsfDeliveryMethod.POLL.uri()),
                "events_requested", List.of(SsfEventTypes.RISC_ACCOUNT_DISABLED)));
    }

    @Test
    void mergeReplacesOnlyWhatTheChangesName() {
        SsfStreamRequest current = SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer secret", List.of("CaepSessionRevoked"),
                "first");
        SsfStreamRequest described = current.merge(SsfStreamRequest.builder().description("second").build());
        assertThat(described.description()).contains("second");
        assertThat(described.delivery()).isEqualTo(current.delivery());
        assertThat(described.eventsRequested()).isEqualTo(current.eventsRequested());

        // the delivery is replaced as a whole: the header does not survive a new one
        SsfStreamRequest polled = current.merge(SsfStreamRequest.builder().delivery(SsfStreamDelivery.poll()).build());
        assertThat(polled.delivery().orElseThrow().authorizationHeader()).isNull();
        assertThat(polled.description()).contains("first");
    }

    @Test
    void propertyTheSpecificationDefinesIsNoAdditionalOne() {
        for (String name : List.of("stream_id", "iss", "aud", "events_supported", "events_requested",
                "events_delivered", "delivery", "min_verification_interval", "inactivity_timeout", "description")) {
            assertThatIllegalArgumentException().as(name)
                .isThrownBy(() -> SsfStreamRequest.builder().property(name, "value"));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> SsfStreamRequest.builder().property(" ", "value"));
        for (String name : List.of("method", "endpoint_url", "authorization_header")) {
            assertThatIllegalArgumentException().as(name)
                .isThrownBy(() -> SsfStreamDelivery.poll().withProperty(name, "value"));
        }
    }

    /**
     * What a transmitter defines for itself: sent as it is, with the request and with its
     * delivery, and not read from what a peer sent.
     */
    @Test
    void additionalPropertiesAreSentAsTheyAre() {
        SsfStreamRequest request = SsfStreamRequest.builder()
            .delivery(SsfStreamDelivery.push(PUSH_ENDPOINT).withProperty("https://vendor.example/batch", 10))
            .eventsRequested("CaepSessionRevoked")
            .property("https://vendor.example/priority", "high")
            .property("https://vendor.example/labels", List.of("a", "b"))
            .build();
        assertThat(request.additionalProperties()).containsOnlyKeys("https://vendor.example/priority",
                "https://vendor.example/labels");
        assertThat(request.claims()).containsEntry("https://vendor.example/priority", "high")
            .containsEntry("https://vendor.example/labels", List.of("a", "b"))
            .containsKeys("delivery", "events_requested");
        assertThat(request.claims().get("delivery")).isEqualTo(Map.of("method", SsfDeliveryMethod.PUSH.uri(),
                "endpoint_url", PUSH_ENDPOINT.toString(), "https://vendor.example/batch", 10));

        // taken out again, and added to a request a factory made
        assertThat(request.withProperty("https://vendor.example/priority", null).additionalProperties())
            .containsOnlyKeys("https://vendor.example/labels");
        assertThat(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null)
            .withProperty("https://vendor.example/priority", "low")
            .claims()).containsEntry("https://vendor.example/priority", "low").containsKey("events_requested");
        assertThat(SsfStreamDelivery.poll().withProperty("x", 1).withProperty("x", null))
            .isEqualTo(SsfStreamDelivery.poll());

        // an update changes the ones it names
        assertThat(request.merge(SsfStreamRequest.builder().property("https://vendor.example/priority", "low").build())
            .additionalProperties()).containsEntry("https://vendor.example/priority", "low")
            .containsKey("https://vendor.example/labels");

        // what a peer sent is read without them
        assertThat(SsfStreamRequest.from(request.claims()).additionalProperties()).isEmpty();
        assertThat(SsfStreamRequest.parse(request.claims()).additionalProperties()).isEmpty();
        assertThat(SsfStreamDelivery.from(request.claims().get("delivery")).additionalProperties()).isEmpty();
        // their values may be secrets
        assertThat(request.toString()).contains("https://vendor.example/priority").doesNotContain("high");
    }

    @Test
    void authorizationHeaderIsNotPrinted() {
        SsfStreamRequest request = SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer secret", List.of(), null);
        assertThat(request.toString()).doesNotContain("secret").contains("(set)");
        assertThat(request.delivery().orElseThrow().toString()).doesNotContain("secret");
        assertThat(SsfStreamConfiguration.from(request.claims()).toString()).doesNotContain("secret");
    }

    @Test
    void configurationIsBuiltFromTheRequestAndLeavesTheHeaderOut() {
        SsfStreamRequest request = SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer secret",
                List.of("CaepSessionRevoked", "https://example.com/unknown"), "test");
        SsfStreamConfiguration configuration = SsfStreamConfiguration.builder(request)
            .streamId("stream-1")
            .issuer("https://transmitter.example")
            .audience(List.of("https://receiver.example"))
            .eventsSupported(List.of("CaepSessionRevoked", "CaepCredentialChange"))
            .minVerificationInterval(Duration.ofSeconds(30))
            .build();

        assertThat(configuration.claims()).containsOnlyKeys("stream_id", "iss", "aud", "delivery", "events_supported",
                "events_requested", "events_delivered", "description", "min_verification_interval");
        assertThat(configuration.streamId()).isEqualTo("stream-1");
        assertThat(configuration.delivery()).isEqualTo(SsfStreamDelivery.push(PUSH_ENDPOINT));
        assertThat(configuration.eventsRequested()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED,
                "https://example.com/unknown");
        assertThat(configuration.eventsDelivered()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(configuration.minVerificationInterval()).isEqualTo(Duration.ofSeconds(30));
        assertThat(configuration.inactivityTimeout()).isNull();
        // the request read back is the one of the receiver, but for the header
        assertThat(configuration.request())
            .isEqualTo(SsfStreamRequest.push(PUSH_ENDPOINT, null, request.eventsRequested().orElseThrow(), "test"));
    }

    @Test
    void configurationNeedsItsStreamAndIssuer() {
        SsfStreamRequest request = SsfStreamRequest.poll(List.of(), null);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfStreamConfiguration.builder(request).issuer("https://transmitter.example").build());
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfStreamConfiguration.builder(request).streamId("stream-1").build());
    }

    @Test
    void streamWithoutRequestedEventsDeliversWhatIsSupportedAndIsPolled() {
        SsfStreamConfiguration configuration = SsfStreamConfiguration.builder(SsfStreamRequest.builder().build())
            .streamId("stream-1")
            .issuer("https://transmitter.example")
            .eventsSupported(List.of("CaepSessionRevoked"))
            .build();
        assertThat(configuration.claims()).doesNotContainKeys("events_requested", "description");
        assertThat(configuration.eventsDelivered()).containsExactly(SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(configuration.delivery()).isEqualTo(SsfStreamDelivery.poll());
    }

    @Test
    void streamDoesNotSatisfyARequestThatDiffers() {
        SsfStreamConfiguration stream = SsfStreamConfiguration.from(Map.of("delivery", PUSH, "events_requested",
                List.of(SsfEventTypes.CAEP_SESSION_REVOKED), "description", "first"));

        assertThat(stream.satisfies(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null))).isFalse();
        assertThat(stream.satisfies(SsfStreamRequest.push(URI.create("https://other.example/push"), null,
                List.of("CaepSessionRevoked"), null)))
            .isFalse();
        assertThat(stream.satisfies(SsfStreamRequest.push(PUSH_ENDPOINT, null, List.of("CaepCredentialChange"), null)))
            .isFalse();
        // the transmitter does not say which header it sends
        assertThat(stream
            .satisfies(SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer secret", List.of("CaepSessionRevoked"), null)))
            .isFalse();
        assertThat(SsfStreamConfiguration.from(Map.of()).satisfies(SsfStreamRequest.poll(List.of(), null))).isFalse();
        // or sends another one than the receiver asks for, of the same length or not
        Map<String, Object> withHeader = new LinkedHashMap<>(PUSH);
        withHeader.put("authorization_header", "Bearer secret");
        SsfStreamConfiguration authorized = SsfStreamConfiguration
            .from(Map.of("delivery", withHeader, "events_requested", List.of(SsfEventTypes.CAEP_SESSION_REVOKED)));
        for (String other : List.of("Bearer secreT", "Bearer secret2", "Bearer", "Bearer s\u00e9cret")) {
            assertThat(authorized
                .satisfies(SsfStreamRequest.push(PUSH_ENDPOINT, other, List.of("CaepSessionRevoked"), null))).as(other)
                .isFalse();
        }
        assertThat(authorized
            .satisfies(SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer secret", List.of("CaepSessionRevoked"), null)))
            .isTrue();
    }

    @Test
    void streamDoesNotSatisfyARequestWithOtherAdditionalProperties() {
        Map<String, Object> delivery = new LinkedHashMap<>(PUSH);
        delivery.put("https://vendor.example/batch", 10);
        SsfStreamConfiguration stream = SsfStreamConfiguration
            .from(Map.of("delivery", delivery, "events_requested", List.of(), "https://vendor.example/priority", "high",
                    "https://vendor.example/options", Map.of("retries", 3L, "regions", List.of("eu", "us"))));
        SsfStreamRequest request = SsfStreamRequest.push(PUSH_ENDPOINT, null, List.of(), null);

        assertThat(stream.satisfies(request.withProperty("https://vendor.example/priority", "low"))).isFalse();
        // one the transmitter does not return may be another than the one it has
        assertThat(stream.satisfies(request.withProperty("https://vendor.example/unknown", "x"))).isFalse();
        assertThat(stream.satisfies(request.withProperty("https://vendor.example/options",
                Map.of("retries", 4, "regions", List.of("eu", "us")))))
            .isFalse();
        assertThat(stream.satisfies(request.withProperty("https://vendor.example/options",
                Map.of("retries", 3, "regions", List.of("us", "eu")))))
            .isFalse();
        SsfStreamDelivery push = SsfStreamDelivery.push(PUSH_ENDPOINT);
        assertThat(stream.satisfies(
                SsfStreamRequest.builder().delivery(push.withProperty("https://vendor.example/batch", 20)).build()))
            .isFalse();
        assertThat(stream.satisfies(
                SsfStreamRequest.builder().delivery(push.withProperty("https://vendor.example/unknown", true)).build()))
            .isFalse();

        // as they are, whatever type a number was read as
        assertThat(stream.satisfies(request.withProperty("https://vendor.example/priority", "high")
            .withProperty("https://vendor.example/options", Map.of("retries", 3, "regions", List.of("eu", "us")))))
            .isTrue();
        assertThat(stream.satisfies(
                SsfStreamRequest.builder().delivery(push.withProperty("https://vendor.example/batch", 10.0)).build()))
            .isTrue();
    }

    @Test
    void streamSatisfiesARequestForWhatItIs() {
        Map<String, Object> delivery = new LinkedHashMap<>(PUSH);
        delivery.put("authorization_header", "Bearer secret");
        SsfStreamConfiguration stream = SsfStreamConfiguration.from(Map.of("delivery", delivery, "events_requested",
                List.of(SsfEventTypes.CAEP_SESSION_REVOKED), "description", "first"));

        assertThat(stream
            .satisfies(SsfStreamRequest.push(PUSH_ENDPOINT, "Bearer secret", List.of("CaepSessionRevoked"), "other")))
            .isTrue();
        assertThat(stream.satisfies(SsfStreamRequest.push(PUSH_ENDPOINT, null, List.of("CaepSessionRevoked"), null)))
            .isTrue();
        // what the request does not name is not compared
        assertThat(stream.satisfies(SsfStreamRequest.builder().build())).isTrue();
        // the poll endpoint is the transmitter's
        SsfStreamConfiguration polled = SsfStreamConfiguration.from(Map.of("delivery",
                Map.of("method", SsfDeliveryMethod.POLL.uri(), "endpoint_url", "https://transmitter.example/poll/1"),
                "events_requested", List.of()));
        assertThat(polled.satisfies(SsfStreamRequest.poll(List.of(), null))).isTrue();
    }

    @Test
    void transmitterSuppliedMembersOfAnUpdateHaveToMatch() {
        SsfStreamConfiguration stream = SsfStreamConfiguration.builder(SsfStreamRequest.poll(List.of(), null))
            .streamId("stream-1")
            .issuer("https://transmitter.example")
            .audience(List.of("https://receiver.example"))
            .eventsSupported(List.of("CaepSessionRevoked"))
            .build();

        assertThat(stream.mismatchOfTransmitterSupplied(Map.of("iss", "https://other.example"))).isEqualTo("iss");
        assertThat(stream.mismatchOfTransmitterSupplied(Map.of("aud", "https://other.example"))).isEqualTo("aud");
        assertThat(stream.mismatchOfTransmitterSupplied(Map.of("events_supported", List.of())))
            .isEqualTo("events_supported");
        assertThat(stream.mismatchOfTransmitterSupplied(Map.of("events_delivered", List.of("x"))))
            .isEqualTo("events_delivered");

        assertThat(stream.mismatchOfTransmitterSupplied(stream.claims())).isNull();
        // an audience may come back as a string
        assertThat(stream.mismatchOfTransmitterSupplied(Map.of("aud", "https://receiver.example"))).isNull();
        assertThat(stream.mismatchOfTransmitterSupplied(Map.of("description", "other"))).isNull();
    }

    @Test
    void lenientReadingLeavesOutWhatItCannotRead() {
        SsfStreamConfiguration stream = SsfStreamConfiguration
            .from(Map.of("delivery", Map.of("method", SsfDeliveryMethod.PUSH.uri(), "endpoint_url", "not a url"),
                    "events_requested", "CaepSessionRevoked", "min_verification_interval", "soon"));
        assertThat(stream.deliveryMethod()).isEqualTo(SsfDeliveryMethod.PUSH.uri());
        assertThat(stream.deliveryEndpointUrl()).isNull();
        assertThat(stream.eventsRequested()).isEmpty();
        assertThat(stream.minVerificationInterval()).isNull();
        assertThat(SsfStreamConfiguration.from(Map.of("delivery", "poll")).delivery()).isNull();
        assertThat(SsfStreamConfiguration.from(null).request().claims()).isEmpty();
    }

    @Test
    void propertyThatIsNullIsOneThatIsNotAskedFor() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("option", null);
        properties.put("other", "value");
        String method = SsfDeliveryMethod.POLL.uri();
        // of a delivery, however it is made
        var delivery = new SsfStreamDelivery(method, null, null, properties);
        assertThat(delivery.additionalProperties()).containsOnlyKeys("other");
        assertThat(delivery.withProperty("other", null).additionalProperties()).isEmpty();
        // and of a stream
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("delivery", Map.of("method", method));
        claims.put("https://vendor.example/option", null);
        assertThat(SsfStreamRequest.parse(claims).additionalProperties()).isEmpty();
        assertThat(SsfStreamRequest.builder()
            .property("https://vendor.example/option", null)
            .build()
            .additionalProperties()).isEmpty();
        // so a transmitter that leaves it out has what was asked for
        var request = SsfStreamRequest.builder().delivery(delivery.withProperty("other", null)).build();
        assertThat(SsfStreamConfiguration.from(Map.of("delivery", Map.of("method", method))).satisfies(request))
            .isTrue();
        // and one that returns null for a value that was asked for has not
        Map<String, Object> returned = new LinkedHashMap<>();
        returned.put("method", method);
        returned.put("other", null);
        assertThat(SsfStreamConfiguration.from(Map.of("delivery", returned))
            .satisfies(SsfStreamRequest.builder().delivery(delivery).build())).isFalse();
    }

    @Test
    void pushDeliveryNeedsAnEndpointAlsoUnderTheNameTheDraftsHadForIt() {
        for (String method : List.of(SsfDeliveryMethod.PUSH.uri(), SsfDeliveryMethod.PUSH.legacyUri())) {
            assertThatExceptionOfType(SsfStreamRequestException.class)
                .isThrownBy(() -> SsfStreamDelivery.parse(Map.of("method", method)))
                .as(method)
                .withMessageContaining("endpoint_url");
        }
        // which a receiver that polls does not name
        assertThat(SsfStreamDelivery.parse(Map.of("method", SsfDeliveryMethod.POLL.legacyUri())).isPoll()).isTrue();
    }

    @Test
    void nameOfAnEventFamilyAsksForAllItsEventTypesAndIsNoEventTypeFromAPeer() {
        // what an application asks for
        SsfStreamRequest request = SsfStreamRequest.builder().eventsRequested("risc", "CaepSessionRevoked").build();
        assertThat(request.eventsRequested().orElseThrow()).containsAll(SsfEventTypes.eventTypes(SsfEventFamily.RISC))
            .contains(SsfEventTypes.CAEP_SESSION_REVOKED)
            .doesNotContain("risc");
        // what a peer sent is event types: the name of a family is not expanded
        Map<String, Object> claims = Map.of("delivery", Map.of("method", SsfDeliveryMethod.POLL.uri()),
                "events_requested", List.of("risc", "CaepSessionRevoked"));
        assertThat(SsfStreamRequest.parse(claims).eventsRequested().orElseThrow()).containsExactly("risc",
                SsfEventTypes.CAEP_SESSION_REVOKED);
        assertThat(SsfStreamRequest.from(claims).eventsRequested().orElseThrow()).containsExactly("risc",
                SsfEventTypes.CAEP_SESSION_REVOKED);
    }

    /**
     * A push is authorized with the authorization_header of the stream (SSF 1.0, section
     * 6.1.1). A password in the URL of the push endpoint is refused, from a receiver and
     * where an application builds the request.
     */
    @Test
    void pushEndpointWithUserInformationIsRefused() {
        assertThatExceptionOfType(SsfStreamRequestException.class)
            .isThrownBy(() -> SsfStreamDelivery.parse(java.util.Map.of("method", SsfDeliveryMethod.PUSH.uri(),
                    "endpoint_url", "https://user:pw0rd@receiver.example/push")))
            .withMessageContaining("user information")
            .withMessageNotContaining("pw0rd");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfStreamDelivery.push(java.net.URI.create("https://user:pw0rd@receiver.example/push")))
            .withMessageContaining("user information")
            .withMessageNotContaining("pw0rd");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> SsfStreamDelivery.push(java.net.URI.create("https://receiver.example/push"))
                .withEndpointUrl(java.net.URI.create("https://user:pw0rd@receiver.example/push")))
            .withMessageContaining("user information")
            .withMessageNotContaining("pw0rd");
    }

    @Test
    void constructedPushDeliveryCannotSendUserInformationInARequest() {
        URI endpoint = URI.create("https://user:push-secret@receiver.example/push");
        assertThatIllegalArgumentException().isThrownBy(() -> SsfStreamRequest.builder()
            .delivery(new SsfStreamDelivery(SsfDeliveryMethod.PUSH.uri(), endpoint, null))
            .build()
            .claims());
    }

    /**
     * A transmitter reads the streams it keeps leniently. One of before user information
     * was refused must not keep it from reading the others: its endpoint counts as not
     * named, and the rest of the request is read.
     */
    @Test
    void endpointWithUserInformationCountsAsNotNamedWhenReadLeniently() {
        SsfStreamRequest read = SsfStreamRequest.from(java.util.Map.of("delivery",
                java.util.Map.of("method", SsfDeliveryMethod.PUSH.uri(), "endpoint_url",
                        "https://user:pw0rd@receiver.example/push", "authorization_header", "Bearer kept"),
                "description", "from before"));
        SsfStreamDelivery delivery = read.delivery().orElseThrow();
        assertThat(delivery.isPush()).isTrue();
        assertThat(delivery.endpointUrl()).isNull();
        assertThat(delivery.authorizationHeader()).isEqualTo("Bearer kept");
        assertThat(read.description()).contains("from before");
        assertThat(read.claims().toString()).doesNotContain("pw0rd");
    }

}
