package org.easyssf.core.support;

import java.net.URI;

import org.easyssf.core.http.SsfHttpException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SsfUrisTests {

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

    @Test
    void textThatIsNoUrlIsLeftAsItIs() {
        assertThat(SsfUris.forMessage("acme")).isEqualTo("acme");
        assertThat(SsfUris.forMessage((String) null)).isEqualTo("null");
        assertThat(SsfUris.forMessage("https://transmitter.example/poll?token=s3cr3t")).doesNotContain("s3cr3t");
        assertThat(SsfUris.forMessage("https://not a url/?token=s3cr3t")).doesNotContain("s3cr3t");
        assertThat(SsfUris.forMessage("https://user:s3cr3t@not a url/")).doesNotContain("s3cr3t");
    }

    /**
     * In a message that is stored or shown, an exception of easyssf says what its message
     * says, and any other one is named by its type: its message is text of somebody else,
     * which may quote a URL as it is.
     */
    @Test
    void exceptionThatIsNoneOfEasyssfIsNamedByItsType() {
        assertThat(SsfUris.reasonOf(new java.io.IOException("GET https://idp.example/poll?token=s3cr3t failed")))
            .isEqualTo("java.io.IOException");
        assertThat(SsfUris.reasonOf(new java.net.ConnectException())).isEqualTo("java.net.ConnectException");
        assertThat(SsfUris.reasonOf(new SsfHttpException("the token endpoint answered with status 503")))
            .isEqualTo("the token endpoint answered with status 503");
        assertThat(SsfUris.reasonOf(null)).isEqualTo("unknown");
    }

    /**
     * An application can make an exception of easyssf, in a store or a token provider of
     * its own. What it says there are not the words of easyssf.
     */
    @Test
    void exceptionOfEasyssfThatSomebodyElseMadeIsNamedByItsType() {
        var ofAnApplication = new org.easyssf.core.stream.SsfStreamRequestException("delivery",
                "GET https://vault.example/v1?token=s3cr3t failed");
        // made here, in a package of easyssf: shown
        assertThat(SsfUris.reasonOf(ofAnApplication)).contains("s3cr3t");
        ofAnApplication
            .setStackTrace(new StackTraceElement[] { new StackTraceElement("com.acme.Vault", "read", "Vault.java", 7),
                    new StackTraceElement("org.easyssf.receiver.poll.SsfPoller", "poll", "SsfPoller.java", 1) });
        assertThat(SsfUris.reasonOf(ofAnApplication)).isEqualTo("org.easyssf.core.stream.SsfStreamRequestException");
        // without a stack trace nobody can say who made it
        ofAnApplication.setStackTrace(new StackTraceElement[0]);
        assertThat(SsfUris.reasonOf(ofAnApplication)).isEqualTo("org.easyssf.core.stream.SsfStreamRequestException");
        // the one type an integration says something with
        SsfHttpException ofAnIntegration = new SsfHttpException("the vault answered with status 503");
        ofAnIntegration.setStackTrace(
                new StackTraceElement[] { new StackTraceElement("com.acme.Vault", "read", "Vault.java", 7) });
        assertThat(SsfUris.reasonOf(ofAnIntegration)).isEqualTo("the vault answered with status 503");
    }

}
