package org.easyssf.conformance.transmitter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import org.easyssf.test.conformance.ConformanceApiClient.PlanModule;
import org.easyssf.test.conformance.ConformanceSuite;
import org.easyssf.test.conformance.transmitter.AbstractTransmitterConformanceTest;
import org.junit.jupiter.api.AfterAll;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;

/**
 * The transmitter plans against the Spring Boot transmitter under test,
 * {@link CtsTransmitterApplication}. Every module gets the application started anew,
 * which is a transmitter without streams, with the same issuer and the same signing key:
 * the key is a file the property {@code easyssf.transmitter.signing.jwk-location} names.
 */
abstract class SpringTransmitterConformanceTest extends AbstractTransmitterConformanceTest {

    private static final String ACCESS_TOKEN = "easyssf-spring-transmitter-access-token";

    // the TLS identity of the system under test that the harness ships; the suite
    // accepts any
    private static final String CERTIFICATE = "classpath:tls/receiver.pem";

    private static final String PRIVATE_KEY = "classpath:tls/receiver-key.pem";

    private final Path signingKey = writeSigningKey();

    private String issuer;

    private ConfigurableApplicationContext application;

    @Override
    protected String issuer(ConformanceSuite suite) {
        if (this.issuer == null) {
            this.issuer = "https://" + suite.systemUnderTestHost() + ":" + transmitterPort();
        }
        return this.issuer;
    }

    @Override
    protected String accessToken() {
        return ACCESS_TOKEN;
    }

    @Override
    protected Set<String> acceptedResults(PlanModule module) {
        // a receiver has one stream here: the second create is answered with 409
        return POLL_ENDPOINT_PER_STREAM_MODULE.equals(module.name()) ? Set.of("PASSED", "SKIPPED")
                : super.acceptedResults(module);
    }

    @Override
    protected void beforeModule(ConformanceSuite suite, PlanModule module) {
        stop();
        this.application = new SpringApplicationBuilder(CtsTransmitterApplication.class)
            .initializers(
                    (context) -> context.getBeanFactory().registerSingleton("suiteSslContext", suite.sslContext()))
            .properties("server.port=" + transmitterPort(), "server.ssl.certificate=" + CERTIFICATE,
                    "server.ssl.certificate-private-key=" + PRIVATE_KEY, "easyssf.transmitter.issuer=" + this.issuer,
                    "easyssf.transmitter.events-supported=CaepSessionRevoked,CaepCredentialChange,"
                            + "CaepDeviceComplianceChange,CaepRiskLevelChange",
                    // CAEP Interoperability Profile 1.0, section 2.3.7; the suite
                    // authenticates with a token it was given all the same
                    "easyssf.transmitter.authorization-schemes=urn:ietf:rfc:6749",
                    "easyssf.transmitter.receivers.conformance-suite.access-token=" + ACCESS_TOKEN,
                    "easyssf.transmitter.receivers.conformance-suite.audience=https://receiver.example/conformance-suite",
                    "easyssf.transmitter.signing.jwk-location=file:" + this.signingKey)
            .run();
    }

    @AfterAll
    void stop() {
        if (this.application != null) {
            this.application.close();
            this.application = null;
        }
    }

    private static Path writeSigningKey() {
        try {
            Path file = Files.createTempFile("easyssf-spring-transmitter-key", ".json");
            file.toFile().deleteOnExit();
            return Files.writeString(file,
                    new RSAKeyGenerator(2048).keyID("conformance-key").generate().toJSONString());
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("Could not generate a signing key", ex);
        }
    }

}
