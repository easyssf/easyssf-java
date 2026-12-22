package org.easyssf.transmitter.conformance;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.test.TestTlsIdentity;
import org.easyssf.test.conformance.ConformanceApiClient.Plan;
import org.easyssf.test.conformance.ConformanceApiClient.PlanModule;
import org.easyssf.test.conformance.ConformanceModuleResult;
import org.easyssf.test.conformance.ConformanceSettings;
import org.easyssf.test.conformance.ConformanceSuite;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.TestTransmitterServer;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.delivery.JdkSsfSetPusher;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.metadata.DefaultSsfTransmitterMetadataProvider;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.fail;

/**
 * Runs a {@link TransmitterConformancePlan plan} of the OpenID conformance suite against
 * the transmitter: the suite, which Testcontainers starts, plays the receiver, and every
 * module of the plan is one test. Each module gets a transmitter without streams, with
 * the same issuer and signing key.
 *
 * <p>
 * The transmitter listens on the port the suite reaches on the Docker host
 * ({@link ConformanceSettings#receiverPort()}, the system under test is a receiver for
 * the harness so far).
 */
@Tag("conformance")
@TestInstance(Lifecycle.PER_CLASS)
abstract class AbstractTransmitterConformanceTest {

    private static final Logger logger = LoggerFactory.getLogger(AbstractTransmitterConformanceTest.class);

    private static final String ACCESS_TOKEN = "easyssf-transmitter-access-token";

    private static final Duration MODULE_TIMEOUT = Duration.ofMinutes(8);

    /**
     * The module of the CAEP Interoperability Profile that waits for events somebody
     * triggers at the transmitter.
     */
    private static final String CAEP_INTEROP_MODULE = "openid-ssf-transmitter-stream-caep-interop";

    /**
     * What a module may end with other than PASSED, and why.
     */
    private static final Map<String, Set<String>> ACCEPTED_RESULTS = Map.of(
            // a receiver has one stream: the second create is answered with 409, which
            // the module takes as "does not apply"
            "openid-ssf-transmitter-poll-endpoint-url-unique-per-stream", Set.of("SKIPPED"));

    private static final SsfSubject USER = SsfSubject
        .from(SsfSubjectIdentifiers.issSub("https://idp.example.com", "user-1234"));

    private final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private ConformanceSuite suite;

    private TestTransmitterServer server;

    private String issuer;

    private Plan plan;

    private SsfTransmitter transmitter;

    protected abstract TransmitterConformancePlan plan();

    @BeforeAll
    void createPlan() {
        createdPlan();
    }

    private Plan createdPlan() {
        if (this.plan == null) {
            this.suite = ConformanceSuite.instance();
            this.server = new TestTransmitterServer(
                    TestTlsIdentity.create(temporaryDirectory(), "localhost").sslContext(),
                    ConformanceSettings.receiverPort());
            this.issuer = this.server.issuer(this.suite.systemUnderTestHost());
            this.plan = this.suite.client().createPlan(plan().planName(), plan().variant(), suiteConfig());
            logger.info("Created plan {} {} with {} modules: {}", plan().planName(), plan().variant(),
                    this.plan.modules().size(), this.plan.url());
        }
        return this.plan;
    }

    private static Path temporaryDirectory() {
        try {
            Path directory = Files.createTempDirectory("easyssf-transmitter-conformance");
            directory.toFile().deleteOnExit();
            return directory;
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @AfterAll
    void stop() {
        if (this.transmitter != null) {
            this.transmitter.close();
        }
        if (this.server != null) {
            this.server.close();
        }
    }

    Stream<PlanModule> modules() {
        return createdPlan().modules().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modules")
    void conformance(PlanModule module) {
        Plan plan = createdPlan();
        startTransmitter(module);
        String moduleId = this.suite.client().startModule(plan, module);
        logger.info("Module {} {} runs: {}", module, moduleId,
                this.suite.baseUri().resolve("/log-detail.html?log=" + moduleId));
        ConformanceModuleResult result = this.suite.client().awaitResult(plan, module, moduleId, MODULE_TIMEOUT);
        logger.info("Module {} ended with {} {}", module.name(), result.status(), result.result());
        boolean accepted = result.finishedWith("PASSED")
                || ACCEPTED_RESULTS.getOrDefault(module.name(), Set.of()).stream().anyMatch(result::finishedWith);
        if (!accepted) {
            logger.error("Full log of the failed module {}:\n{}", module, result.logs().toPrettyString());
            fail(result.summary());
        }
    }

    /**
     * A transmitter without streams for the module, so that what one module leaves behind
     * does not reach the next.
     */
    private void startTransmitter(PlanModule module) {
        if (this.transmitter != null) {
            this.transmitter.close();
        }
        DefaultSsfTransmitterMetadataProvider metadata = new DefaultSsfTransmitterMetadataProvider(this.issuer);
        // CAEP Interoperability Profile 1.0, section 2.3.7; the suite authenticates with
        // a token it was given all the same
        metadata.setAuthorizationSchemes(List.of("urn:ietf:rfc:6749"));
        SsfTransmitter transmitter = new SsfTransmitter(metadata, this.signer);
        transmitter.setEventsSupported(List.of("CaepSessionRevoked", "CaepCredentialChange",
                "CaepDeviceComplianceChange", "CaepRiskLevelChange"));
        transmitter.setAudience((receiver) -> List.of("https://receiver.example/" + receiver));
        transmitter.setPusher(new JdkSsfSetPusher(HttpClient.newBuilder()
            .sslContext(trusting(this.suite))
            .connectTimeout(Duration.ofSeconds(10))
            .build()));
        if (CAEP_INTEROP_MODULE.equals(module.name())) {
            // the module asks for a verification and then waits for the events: nobody
            // is there to trigger them, so the verification request does
            transmitter.setVerificationListener((stream) -> publishCaepEvents(transmitter, stream));
        }
        this.transmitter = transmitter;
        this.server.serve(new SsfTransmitterEndpoints(transmitter,
                new FixedTokenSsfReceiverAuthenticator("conformance-suite", ACCESS_TOKEN)));
    }

    private static void publishCaepEvents(SsfTransmitter transmitter, SsfEventStream stream) {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> reason = Map.of("en", "Triggered for the conformance test");
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked",
                Map.of("event_timestamp", now, "initiating_entity", "admin", "reason_admin", reason)), USER);
        transmitter
            .publish(
                    SsfCaepEvent.of("CaepCredentialChange", Map.of("event_timestamp", now, "credential_type",
                            "password", "change_type", "update", "initiating_entity", "user", "reason_admin", reason)),
                    USER);
        transmitter.publish(SsfCaepEvent.of("CaepDeviceComplianceChange",
                Map.of("event_timestamp", now, "previous_status", "compliant", "current_status", "not-compliant",
                        "initiating_entity", "policy", "reason_admin", reason)),
                USER);
        transmitter.publish(
                SsfCaepEvent.of("CaepRiskLevelChange",
                        Map.of("event_timestamp", now, "principal", "USER", "previous_level", "LOW", "current_level",
                                "HIGH", "risk_reason", "PASSWORD_FOUND_IN_DATA_BREACH", "initiating_entity", "system")),
                USER);
        logger.info("Published the CAEP events for stream {}", stream.streamId());
    }

    private JsonNode suiteConfig() {
        String alias = "easyssf-transmitter-" + plan().name().toLowerCase(Locale.ROOT).replace('_', '-');
        return JsonMapper.builder()
            .build()
            .valueToTree(Map.of("alias", alias, "description",
                    "easyssf transmitter: " + plan().planName() + ", " + plan().deliveryMethod() + " delivery", "ssf",
                    Map.of("transmitter", Map.of("issuer", this.issuer, "access_token", ACCESS_TOKEN))));
    }

    /**
     * The pushes go to the suite, whose certificate is its own.
     */
    private static SSLContext trusting(ConformanceSuite suite) {
        try {
            KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
            trustStore.load(null, null);
            trustStore.setCertificateEntry("conformance-suite", suite.certificate());
            TrustManagerFactory trustManagers = TrustManagerFactory
                .getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trustStore);
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, trustManagers.getTrustManagers(), null);
            return sslContext;
        }
        catch (Exception ex) {
            throw new IllegalStateException("Could not trust the certificate of the conformance suite", ex);
        }
    }

}
