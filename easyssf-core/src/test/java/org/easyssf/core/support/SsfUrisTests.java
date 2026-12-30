package org.easyssf.core.support;

import java.net.URI;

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
    }

}
