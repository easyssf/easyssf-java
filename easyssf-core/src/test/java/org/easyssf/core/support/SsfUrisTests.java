package org.easyssf.core.support;

import java.net.URI;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SsfUrisTests {

    @Test
    void quotedUrlsKeepQuerySecretsOutOfMessagesWithIpv6AndPathParameters() {
        for (String url : new String[] { "https://[::1]:8443/poll?key=test-secret",
                "https://idp.example/streams;v=1?key=test-secret", "https://idp.example/a,b?key=test-secret",
                "https://idp.example/poll?scope=a,b&key=test-secret" }) {
            assertThat(SsfUris.withoutUrlSecrets("Cannot GET " + url)).as(url).doesNotContain("test-secret");
        }
    }

    @Test
    void urlInAMessageHasNoQueryFragmentOrUserInformation() {
        for (String secret : new String[] { "https://transmitter.example/poll?token=s3cr3t",
                "https://transmitter.example/poll#s3cr3t", "https://user:s3cr3t@transmitter.example/poll",
                "https://transmitter.example/poll?a=1&token=s3cr3t#s3cr3t" }) {
            assertThat(SsfUris.forMessage(URI.create(secret))).as(secret)
                .isEqualTo("https://transmitter.example/poll (the rest of the URL is left out)");
            assertThat(SsfUris.forMessage(secret)).as(secret).doesNotContain("s3cr3t");
        }
        // what holds no secret is as it was, and says nothing was left out
        assertThat(SsfUris.forMessage(URI.create("https://transmitter.example:8443/tenants/a/poll")))
            .isEqualTo("https://transmitter.example:8443/tenants/a/poll");
        assertThat(SsfUris.forMessage(URI.create("https://transmitter.example")))
            .isEqualTo("https://transmitter.example");
        assertThat(SsfUris.forMessage(URI.create("http://[::1]:9000/poll?x=s3cr3t")))
            .isEqualTo("http://[::1]:9000/poll (the rest of the URL is left out)");
    }

    @Test
    void whatIsNoUrlWithAHostIsNotQuoted() {
        assertThat(SsfUris.forMessage((URI) null)).isEqualTo("null");
        assertThat(SsfUris.forMessage(URI.create("urn:s3cr3t"))).doesNotContain("s3cr3t");
        assertThat(SsfUris.forMessage(URI.create("/poll?token=s3cr3t"))).doesNotContain("s3cr3t");
    }

    /**
     * What somebody else says may quote a URL: the message of an HTTP client, what a
     * transmitter answers. Every URL in it loses what may be a secret, whichever it is.
     */
    @Test
    void textOfSomebodyElseHasNoSecretsOfTheUrlsItQuotes() {
        assertThat(SsfUris.withoutUrlSecrets(
                "I/O error on POST request for \"https://user:pw0rd@idp.example/poll?token=s3cr3t\": timeout, see"
                        + " https://auth.example/token?key=s3cr3t."))
            .doesNotContain("s3cr3t", "pw0rd")
            .contains("https://idp.example/poll", "https://auth.example/token", "timeout");
        assertThat(SsfUris.withoutUrlSecrets("no URL in here")).isEqualTo("no URL in here");
        assertThat(SsfUris.withoutUrlSecrets("at https://idp.example/poll, twice"))
            .isEqualTo("at https://idp.example/poll, twice");
        assertThat(SsfUris.withoutUrlSecrets(null)).isNull();
        // the query of the URL that was called, also where it stands alone
        URI called = URI.create("https://idp.example/poll?token=s3cr3t");
        assertThat(SsfUris.withoutSecretsOf("refused: token=s3cr3t at " + called, called)).doesNotContain("s3cr3t");
    }

    @Test
    void exceptionIsDescribedWithItsCausesAndWithoutTheSecretsOfUrls() {
        Exception ex = new IllegalStateException("Poll request to https://idp.example/poll failed",
                new java.io.IOException("I/O error on GET request for \"https://idp.example/poll?token=s3cr3t\"",
                        new java.net.ConnectException("Connection refused")));
        assertThat(SsfUris.describe(ex)).doesNotContain("s3cr3t")
            .contains("java.lang.IllegalStateException: Poll request to https://idp.example/poll failed")
            .contains("caused by java.io.IOException")
            .contains("caused by java.net.ConnectException: Connection refused");
        assertThat(SsfUris.describe(null)).isEmpty();
    }

    @Test
    void textThatIsNoUrlIsLeftAsItIs() {
        assertThat(SsfUris.forMessage("acme")).isEqualTo("acme");
        assertThat(SsfUris.forMessage((String) null)).isEqualTo("null");
        assertThat(SsfUris.forMessage("https://transmitter.example/poll?token=s3cr3t")).doesNotContain("s3cr3t");
        assertThat(SsfUris.forMessage("https://not a url/?token=s3cr3t")).doesNotContain("s3cr3t");
    }

    @Test
    void quotedUrlsWithAnApostropheKeepTheQueryOutOfTheMessage() {
        String url = "https://idp.example/users/O'Connor?token=query-secret";
        assertThat(SsfUris.withoutUrlSecrets("Cannot GET " + url)).doesNotContain("query-secret");
    }

    @Test
    void quotedUrlsWithoutASpaceBetweenThemKeepUserInfoOutOfTheMessage() {
        String urls = "https://one.example/path,https://user:second-secret@two.example/path";
        assertThat(SsfUris.withoutUrlSecrets("Tried " + urls)).doesNotContain("second-secret");
    }

    /**
     * Where a URL ends in a text is a guess, so the guess leaves out too much rather than
     * too little.
     */
    @Test
    void urlInATextIsCutGenerouslyWhereItsEndIsNotCertain() {
        // a URL in the query of another one
        assertThat(SsfUris.withoutUrlSecrets("see https://a.example/login?next=https://b.example/cb?code=s3cr3t now"))
            .doesNotContain("s3cr3t")
            .contains("https://a.example/login", "now");
        // what a URL that cannot be parsed is quoted with
        assertThat(SsfUris
            .withoutUrlSecrets("Illegal character in authority at index 8: https://bad host.example/path?key=s3cr3t"))
            .isEqualTo("Illegal character in authority at index 8");
        // quoted with apostrophes, and ending a sentence
        assertThat(SsfUris.withoutUrlSecrets("at 'https://idp.example/poll', twice."))
            .isEqualTo("at 'https://idp.example/poll', twice.");
        assertThat(SsfUris.withoutUrlSecrets("at 'https://idp.example/poll?token=s3cr3t', twice."))
            .doesNotContain("s3cr3t")
            .contains("https://idp.example/poll", "twice.");
    }

}
