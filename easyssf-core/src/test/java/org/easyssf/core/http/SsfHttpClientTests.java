package org.easyssf.core.http;

import java.io.IOException;
import java.net.URI;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class SsfHttpClientTests {

    private static final SsfHttpRequest REQUEST = SsfHttpRequest.get(URI.create("https://idp.example/jwks?key=s3cret"));

    /**
     * The HTTP clients of some frameworks throw nothing that is checked. What calls the
     * other side has to take that for a call that failed, and not for anything else.
     */
    @Test
    void uncheckedExceptionOfAClientIsACallThatFailedWithoutItsWords() {
        SsfHttpClient client = (request) -> {
            throw new IllegalStateException("GET failed for " + request.uri());
        };
        assertThatExceptionOfType(SsfHttpException.class).isThrownBy(() -> client.send(REQUEST))
            .withMessage("The request failed: java.lang.IllegalStateException")
            .withNoCause();
    }

    /**
     * An exception of easyssf that an implementation made itself is not one easyssf
     * wrote: its words are not shown either.
     */
    @Test
    void uncheckedExceptionOfEasyssfThatAClientThrowsIsNamedByItsTypeAsWell() {
        SsfHttpClient client = (request) -> {
            throw new org.easyssf.core.SsfSettingsException(org.easyssf.core.SsfSettingsException.Setting.EVENT_ALIAS,
                    "alias", "GET failed for " + request.uri(), "no");
        };
        assertThatExceptionOfType(SsfHttpException.class).isThrownBy(() -> client.send(REQUEST))
            .withMessage("The request failed: org.easyssf.core.SsfSettingsException")
            .withNoCause();
    }

    @Test
    void checkedExceptionAndResponseOfAClientArePassedOn() throws Exception {
        IOException failure = new IOException("no route");
        SsfHttpClient failing = (request) -> {
            throw failure;
        };
        assertThatExceptionOfType(IOException.class).isThrownBy(() -> failing.send(REQUEST)).isSameAs(failure);
        SsfHttpResponse response = new SsfHttpResponse(204, Map.of(), null);
        SsfHttpClient answering = (request) -> response;
        assertThat(answering.send(REQUEST)).isSameAs(response);
    }

}
