package org.easyssf.test.conformance;

import java.util.Locale;
import java.util.Optional;

/**
 * How the conformance tests start the suite and expose the system under test, taken from
 * system properties ({@code -Dcts.suite.image=...}) or environment variables
 * ({@code CTS_SUITE_IMAGE}).
 */
public final class ConformanceSettings {

    static final String SUITE_IMAGE = "cts.suite.image";

    static final String SUITE_NGINX_IMAGE = "cts.suite.nginx-image";

    static final String SUITE_MONGODB_IMAGE = "cts.suite.mongodb-image";

    /**
     * The host port the suite listens on. Fixed, as the suite has to know its own URL
     * before it starts.
     */
    static final String SUITE_PORT = "cts.suite.port";

    /**
     * The port the system under test listens on, a receiver or a transmitter. Fixed, as
     * the suite reaches it on the Docker host and the port has to be exposed to its
     * containers before they start.
     */
    static final String SYSTEM_UNDER_TEST_PORT = "cts.system-under-test.port";

    /**
     * The name the port of the system under test had while the harness knew receivers
     * only; still read.
     */
    static final String RECEIVER_PORT = "cts.receiver.port";

    /**
     * The suite release the default images are: release-v5.3.5 of 2026-11-24, pinned by
     * the digest of its multi-platform image. Its SSF receiver tests are those of
     * release-v5.3.2, the first release with the fix of the poll race of release-v5.3.1;
     * not older than that. The single place to change the images.
     */
    static final String DEFAULT_SUITE_IMAGE = "registry.gitlab.com/openid/conformance-suite@sha256:576ad9d6ea4230a6d58623a03c17c74e2ae1438cceec252f8721daa53a705961";

    static final String DEFAULT_SUITE_NGINX_IMAGE = "registry.gitlab.com/openid/conformance-suite/nginx@sha256:fd5ae05bf2a8f246f600b16a198dd670051bbad44f0b59d903da6e294e02707d";

    /**
     * The suite's own compose file runs MongoDB 6.0.13, as the suite does in production.
     * For the tests here a current release, with far fewer known vulnerabilities, works
     * just as well: mongo:9.0.4, pinned by digest like the suite images. Not older:
     * MongoDB 8.0 and newer refuse to start on a Linux kernel from 6.19 up to 7.0.13 (a
     * tcmalloc incompatibility, SERVER-121912), and before 9.0.4 they took Ubuntu's 7.0
     * kernels, the ones of GitHub's runners since October 2026, for 7.0.0
     * (SERVER-131779).
     */
    static final String DEFAULT_SUITE_MONGODB_IMAGE = "mongo@sha256:dc28ed5a9d0fc616903c3f463bb1e53b92b49f441721b91926e87d90bf957ce8";

    static final int DEFAULT_SUITE_PORT = 18443;

    static final int DEFAULT_SYSTEM_UNDER_TEST_PORT = 9444;

    private ConformanceSettings() {
    }

    public static String suiteImage() {
        return get(SUITE_IMAGE).orElse(DEFAULT_SUITE_IMAGE);
    }

    public static String suiteNginxImage() {
        return get(SUITE_NGINX_IMAGE).orElse(DEFAULT_SUITE_NGINX_IMAGE);
    }

    public static String suiteMongoDbImage() {
        return get(SUITE_MONGODB_IMAGE).orElse(DEFAULT_SUITE_MONGODB_IMAGE);
    }

    public static int suitePort() {
        return get(SUITE_PORT).map(Integer::parseInt).orElse(DEFAULT_SUITE_PORT);
    }

    /**
     * @return the port the system under test listens on, the one the suite can reach
     */
    public static int systemUnderTestPort() {
        return get(SYSTEM_UNDER_TEST_PORT).or(() -> get(RECEIVER_PORT))
            .map(Integer::parseInt)
            .orElse(DEFAULT_SYSTEM_UNDER_TEST_PORT);
    }

    /**
     * @param property the name of a setting, e.g. {@code cts.suite.port}
     * @return the system property of that name or, if there is none, the environment
     * variable ({@code CTS_SUITE_PORT})
     */
    public static Optional<String> get(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            value = System.getenv(property.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_'));
        }
        return (value != null && !value.isBlank()) ? Optional.of(value.trim()) : Optional.empty();
    }

}
