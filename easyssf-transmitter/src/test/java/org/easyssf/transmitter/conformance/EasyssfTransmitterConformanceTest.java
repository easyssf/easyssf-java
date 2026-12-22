package org.easyssf.transmitter.conformance;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.test.TestTlsIdentity;
import org.easyssf.test.conformance.ConformanceApiClient.PlanModule;
import org.easyssf.test.conformance.ConformanceSuite;
import org.easyssf.test.conformance.transmitter.AbstractTransmitterConformanceTest;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.TestTransmitterServer;
import org.easyssf.transmitter.auth.FixedTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.delivery.JdkSsfSetPusher;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.metadata.DefaultSsfTransmitterMetadataProvider;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.junit.jupiter.api.AfterAll;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The transmitter of this module as the transmitter under test of the plans of
 * {@code easyssf-test-conformance-transmitter}. Each module gets a transmitter without
 * streams, with the same issuer and signing key.
 */
abstract class EasyssfTransmitterConformanceTest extends AbstractTransmitterConformanceTest {

    private static final Logger logger = LoggerFactory.getLogger(EasyssfTransmitterConformanceTest.class);

    private static final String ACCESS_TOKEN = "easyssf-transmitter-access-token";

    private static final SsfSubject USER = SsfSubject
        .from(SsfSubjectIdentifiers.issSub("https://idp.example.com", "user-1234"));

    private final NimbusSsfSetSigner signer = NimbusSsfSetSigner.generate();

    private TestTransmitterServer server;

    private String issuer;

    private SsfTransmitter transmitter;

    @Override
    protected String issuer(ConformanceSuite suite) {
        if (this.server == null) {
            this.server = new TestTransmitterServer(
                    TestTlsIdentity.create(temporaryDirectory(), "localhost").sslContext(), transmitterPort());
            this.issuer = this.server.issuer(suite.systemUnderTestHost());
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
        // the pushes go to the suite, whose certificate is its own
        transmitter.setPusher(new JdkSsfSetPusher(
                HttpClient.newBuilder().sslContext(suite.sslContext()).connectTimeout(Duration.ofSeconds(10)).build()));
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

}
