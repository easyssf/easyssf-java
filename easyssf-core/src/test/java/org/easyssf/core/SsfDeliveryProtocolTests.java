package org.easyssf.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SsfDeliveryProtocolTests {

    @Test
    void membersAreGroupedByTheMessageTheyBelongTo() {
        // RFC 8936, section 2.2
        assertThat(SsfDeliveryProtocol.POLL_REQUEST_MEMBERS).containsExactlyInAnyOrder("maxEvents", "returnImmediately",
                "ack", "setErrs");
        // RFC 8936, section 2.3
        assertThat(SsfDeliveryProtocol.POLL_RESPONSE_MEMBERS).containsExactlyInAnyOrder("sets", "moreAvailable");
        // RFC 8935, section 2.3
        assertThat(SsfDeliveryProtocol.ERROR_MEMBERS).containsExactlyInAnyOrder("err", "description");
    }

    @Test
    void codeThatIsNotKnownIsNotTaken() {
        assertThat(SsfDeliveryProtocol.knownErrorCode("Bearer eyJhbGciOi")).isNull();
        assertThat(SsfDeliveryProtocol.knownErrorCode(42)).isNull();
        assertThat(SsfDeliveryProtocol.knownErrorCode(null)).isNull();
    }

    @Test
    void codesOfTheSpecificationsAndOfEasyssfAreKnown() {
        assertThat(SsfDeliveryProtocol.knownErrorCode("invalid_key")).isEqualTo("invalid_key");
        assertThat(SsfDeliveryProtocol.knownErrorCode("invalid_token")).isEqualTo("invalid_token");
        assertThat(SsfDeliveryProtocol.knownErrorCode("invalid_state")).isEqualTo("invalid_state");
    }

}
