package org.easyssf.receiver.spring.boot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.http.SsfHttpClient;
import org.easyssf.receiver.spring.boot.http.RestClientSsfHttpClient;
import org.easyssf.receiver.stream.SsfReceiverStream;
import org.easyssf.test.TestTlsIdentity;
import org.easyssf.test.TestTransmitter;
import org.easyssf.test.TestTransmitter.MetadataLocation;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.FileSystemUtils;

import com.nimbusds.jwt.JWTClaimsSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;

/**
 * A receiver that authenticates with its certificate (OAuth 2.0 Mutual-TLS Client
 * Authentication, RFC 8705), configured with an SSL bundle and the properties alone. The
 * transmitter serves over TLS, issues the token to the certificate of the handshake and
 * accepts it only with that certificate: the {@code RestClient} that asks for the token
 * and manages the stream and the client of the JDK that long polls both have to present
 * it.
 */
@SpringBootTest(properties = { "easyssf.receiver.jdbc.enabled=false", "easyssf.receiver.delivery-method=poll",
        "easyssf.receiver.stream.management=receiver", "easyssf.receiver.stream.events-requested=CaepSessionRevoked",
        "easyssf.receiver.poll.interval=100ms", "easyssf.receiver.poll.initial-delay=0s",
        "easyssf.receiver.poll.long-polling=true", "easyssf.receiver.poll.long-polling-hold=1s",
        "easyssf.receiver.oauth2.client-id=" + TestTransmitter.CLIENT_ID,
        "easyssf.receiver.oauth2.client-authentication-method=tls-client-auth",
        "easyssf.receiver.http.ssl.bundle=receiver", "spring.ssl.bundle.jks.receiver.keystore.type=PKCS12",
        "spring.ssl.bundle.jks.receiver.keystore.password=" + TestTlsIdentity.PASSWORD,
        "spring.ssl.bundle.jks.receiver.truststore.type=PKCS12",
        "spring.ssl.bundle.jks.receiver.truststore.password=" + TestTlsIdentity.PASSWORD })
class MutualTlsIntegrationTests {

    private static final Path directory = temporaryDirectory();

    private static final TestTlsIdentity transmitterIdentity = TestTlsIdentity.create(directory, "transmitter");

    private static final TestTlsIdentity receiverIdentity = TestTlsIdentity.create(directory, "receiver");

    private static final TestTransmitter transmitter = new TestTransmitter(MetadataLocation.SSF,
            transmitterIdentity.sslContext(receiverIdentity));

    static {
        transmitter.requireClientCertificate(receiverIdentity.certificate());
    }

    @Autowired
    private SsfReceiverStream receiverStream;

    @Autowired
    private SsfHttpClient httpClient;

    @Autowired
    private List<String> handledSets;

    @DynamicPropertySource
    static void transmitterProperties(DynamicPropertyRegistry registry) {
        Path trustStore = TestTlsIdentity.writeTrustStore(directory.resolve("truststore.p12"), transmitterIdentity);
        registry.add("easyssf.receiver.transmitter-issuer", transmitter::issuer);
        registry.add("easyssf.receiver.oauth2.token-uri", transmitter::tokenUri);
        registry.add("spring.ssl.bundle.jks.receiver.keystore.location",
                () -> "file:" + receiverIdentity.keyStoreFile());
        registry.add("spring.ssl.bundle.jks.receiver.truststore.location", () -> "file:" + trustStore);
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
        FileSystemUtils.deleteRecursively(directory.toFile());
    }

    @Test
    void registersItsStreamAndLongPollsWithATokenBoundToItsCertificate() {
        assertThat(transmitter.issuer()).startsWith("https://");
        await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        assertThat(transmitter.streams()).hasSize(1);
        assertThat(this.httpClient).isInstanceOf(RestClientSsfHttpClient.class);

        // held by the transmitter until the SET is queued: the long poll of the JDK
        // client
        transmitter.setLongPollHold(Duration.ofSeconds(1));
        JWTClaimsSet set = transmitter.setClaims("CaepSessionRevoked", opaque("session-1"))
            .audience(this.receiverStream.getAudience())
            .build();
        transmitter.queueSet(transmitter.signSet(set));
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.acknowledgedSets().contains(set.getJWTID()));

        assertThat(this.handledSets).contains("session-1");
        assertThat(transmitter.lastPollRequest()).doesNotContainEntry("returnImmediately", true);
        assertThat(transmitter.tokenRequests()).isEqualTo(1);
        // neither the token request nor a request with the token came without the
        // certificate
        assertThat(transmitter.clientAuthenticationFailures()).isEmpty();
    }

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("easyssf-mutual-tls");
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class MutualTlsApplication {

        @Bean
        List<String> handledSets() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        SsfEventHandler recordingHandler(List<String> handledSets) {
            return (eventContext) -> handledSets.add(eventContext.subjectFor("CaepSessionRevoked").opaqueId());
        }

    }

}
