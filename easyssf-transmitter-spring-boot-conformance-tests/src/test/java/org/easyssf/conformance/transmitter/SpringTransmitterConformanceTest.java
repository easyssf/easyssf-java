package org.easyssf.conformance.transmitter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.easyssf.test.conformance.ConformanceApiClient.PlanModule;
import org.easyssf.test.conformance.ConformanceSuite;
import org.easyssf.test.conformance.transmitter.AbstractTransmitterConformanceTest;
import org.junit.jupiter.api.AfterAll;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;

/**
 * The transmitter plans against the Spring Boot transmitter under test,
 * {@link CtsTransmitterApplication}. Every module gets the application started anew,
 * which is a transmitter without streams, with the same issuer and the same signing key:
 * the key is a file the property {@code easyssf.transmitter.signing.jwk-location} names.
 *
 * <p>
 * The transmitter keeps its streams and its outbox in memory. With the system property
 * {@code easyssf.conformance.store=postgresql} it keeps them in a PostgreSQL that is
 * started for the run, through the JDBC stores, and its tables are dropped before every
 * module; {@code easyssf.conformance.parallel=true} lets it deliver as several instances
 * at once would, without the lock.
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
        this.application = new SpringApplicationBuilder(CtsTransmitterApplication.class).properties(storeProperties())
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

    /**
     * Where the transmitter keeps its state, as properties of the application.
     */
    private static String[] storeProperties() {
        List<String> properties = new ArrayList<>();
        if (Boolean.getBoolean("easyssf.conformance.parallel")) {
            properties.add("easyssf.transmitter.outbox.parallel=true");
        }
        if (!"postgresql".equals(System.getProperty("easyssf.conformance.store"))) {
            // in memory: the JDBC starter is on the class path for the other case only
            properties.add("spring.autoconfigure.exclude="
                    + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration");
            return properties.toArray(String[]::new);
        }
        PostgreSQLContainer postgres = Database.postgres();
        // a transmitter without streams for every module: the tables are created anew
        try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); Statement statement = connection.createStatement()) {
            for (String table : List.of("EASYSSF_OUTBOX", "EASYSSF_OUTBOX_LOCK", "EASYSSF_STREAM",
                    "EASYSSF_STREAM_SUBJECT", "EASYSSF_RECEIVER")) {
                statement.execute("DROP TABLE IF EXISTS " + table);
            }
        }
        catch (SQLException ex) {
            throw new IllegalStateException("Could not empty the database of the transmitter", ex);
        }
        properties.add("spring.datasource.url=" + postgres.getJdbcUrl());
        properties.add("spring.datasource.username=" + postgres.getUsername());
        properties.add("spring.datasource.password=" + postgres.getPassword());
        properties.add("easyssf.transmitter.jdbc.initialize-schema=always");
        return properties.toArray(String[]::new);
    }

    /**
     * The database of a run, started when the first module asks for it and stopped by
     * Testcontainers when the tests are over.
     */
    private static final class Database {

        private static PostgreSQLContainer postgres;

        // a lock rather than a synchronized method is not needed here: the modules of a
        // plan run one after another
        static PostgreSQLContainer postgres() {
            if (postgres == null) {
                postgres = new PostgreSQLContainer("postgres:18.4");
                postgres.start();
            }
            return postgres;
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
