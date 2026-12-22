package org.easyssf.receiver.spring.boot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.stream.SsfReceiverStream;
import org.easyssf.test.TestTransmitter;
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

import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;

/**
 * A receiver that authenticates at the token endpoint with a JWT of the platform it runs
 * on (RFC 7523, section 2.2), here the projected service account token of a Kubernetes
 * pod in a file, configured with the properties alone. The transmitter federates with the
 * cluster: it verifies the token with the key of the cluster and takes the service
 * account for the client.
 */
@SpringBootTest(properties = { "easyssf.receiver.jdbc.enabled=false", "easyssf.receiver.delivery-method=poll",
        "easyssf.receiver.stream.management=receiver", "easyssf.receiver.stream.events-requested=CaepSessionRevoked",
        "easyssf.receiver.poll.interval=100ms", "easyssf.receiver.poll.initial-delay=0s",
        "easyssf.receiver.oauth2.client-authentication-method=client-assertion" })
class ClientAssertionIntegrationTests {

    private static final String CLUSTER = "https://kubernetes.default.svc.cluster.local";

    private static final String SERVICE_ACCOUNT = "system:serviceaccount:apps:ssf-receiver";

    private static final Path tokenFile = temporaryDirectory().resolve("token");

    private static final TestTransmitter transmitter = new TestTransmitter();

    @Autowired
    private SsfReceiverStream receiverStream;

    @Autowired
    private List<String> handledSets;

    @DynamicPropertySource
    static void transmitterProperties(DynamicPropertyRegistry registry) throws IOException {
        projectToken(TestTransmitter.generateKey(2048, "cluster-key-1"));
        registry.add("easyssf.receiver.transmitter-issuer", transmitter::issuer);
        registry.add("easyssf.receiver.oauth2.token-uri", transmitter::tokenUri);
        registry.add("easyssf.receiver.oauth2.client-assertion.file", tokenFile::toString);
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
        FileSystemUtils.deleteRecursively(tokenFile.getParent().toFile());
    }

    @Test
    void registersItsStreamAndPollsWithATokenItGotForTheTokenOfThePlatform() throws Exception {
        await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        assertThat(transmitter.streams()).hasSize(1);

        String first = queueSet("session-1");
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.acknowledgedSets().contains(first));
        assertThat(this.handledSets).contains("session-1");
        assertThat(transmitter.clientAuthenticationFailures()).isEmpty();

        // the cluster signs with a new key and the kubelet replaces the token in the
        // file: the next token request reads it from there, the one read before would be
        // refused
        int tokenRequests = transmitter.tokenRequests();
        projectToken(TestTransmitter.generateKey(2048, "cluster-key-2"));
        transmitter.expireAccessTokens();
        String second = queueSet("session-2");
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.acknowledgedSets().contains(second));
        assertThat(transmitter.tokenRequests()).isGreaterThan(tokenRequests);
        assertThat(transmitter.clientAuthenticationFailures()).isEmpty();
    }

    /**
     * What the cluster and the kubelet do: the transmitter trusts the key of the cluster,
     * and the token of the service account is in the file.
     */
    private static void projectToken(RSAKey clusterKey) throws IOException {
        transmitter.requireClientAssertion(CLUSTER, SERVICE_ACCOUNT, clusterKey.toPublicJWK());
        // written beside the file and moved over it, as the receiver may read meanwhile
        Path written = Files.writeString(tokenFile.resolveSibling("token.new"),
                transmitter.signClientAssertion(clusterKey, CLUSTER, SERVICE_ACCOUNT, Instant.now().plusSeconds(600)));
        Files.move(written, tokenFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private String queueSet(String sessionId) {
        JWTClaimsSet set = transmitter.setClaims("CaepSessionRevoked", opaque(sessionId))
            .audience(this.receiverStream.getAudience())
            .build();
        transmitter.queueSet(transmitter.signSet(set));
        return set.getJWTID();
    }

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("easyssf-client-assertion");
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class ClientAssertionApplication {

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
