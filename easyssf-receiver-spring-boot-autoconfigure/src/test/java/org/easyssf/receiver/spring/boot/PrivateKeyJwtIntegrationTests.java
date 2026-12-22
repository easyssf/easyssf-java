package org.easyssf.receiver.spring.boot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.http.SsfHttpClient;
import org.easyssf.receiver.spring.boot.http.RestClientSsfHttpClient;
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
 * A receiver that authenticates at the token endpoint with {@code private_key_jwt} (RFC
 * 7523), configured with the properties alone: the transmitter verifies the assertion the
 * receiver signs with its key before it issues the token the stream is registered and
 * polled with.
 */
@SpringBootTest(properties = { "easyssf.receiver.jdbc.enabled=false", "easyssf.receiver.delivery-method=poll",
        "easyssf.receiver.stream.management=receiver", "easyssf.receiver.stream.events-requested=CaepSessionRevoked",
        "easyssf.receiver.poll.interval=100ms", "easyssf.receiver.poll.initial-delay=0s",
        "easyssf.receiver.oauth2.client-id=" + TestTransmitter.CLIENT_ID,
        "easyssf.receiver.oauth2.client-authentication-method=private-key-jwt",
        "easyssf.receiver.oauth2.private-key-jwt.key-id=receiver-key" })
class PrivateKeyJwtIntegrationTests {

    private static final Path directory = temporaryDirectory();

    private static final KeyPair keyPair = rsaKeyPair();

    private static final TestTransmitter transmitter = new TestTransmitter();

    static {
        transmitter
            .requirePrivateKeyJwt(new RSAKey.Builder((RSAPublicKey) keyPair.getPublic()).keyID("receiver-key").build());
    }

    @Autowired
    private SsfReceiverStream receiverStream;

    @Autowired
    private SsfHttpClient httpClient;

    @Autowired
    private List<String> handledSets;

    @DynamicPropertySource
    static void transmitterProperties(DynamicPropertyRegistry registry) throws IOException {
        Path keyFile = Files.writeString(directory.resolve("receiver.key"), pem(keyPair));
        registry.add("easyssf.receiver.transmitter-issuer", transmitter::issuer);
        registry.add("easyssf.receiver.oauth2.token-uri", transmitter::tokenUri);
        registry.add("easyssf.receiver.oauth2.private-key-jwt.private-key", () -> "file:" + keyFile);
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
        FileSystemUtils.deleteRecursively(directory.toFile());
    }

    @Test
    void registersItsStreamAndPollsWithATokenItGotForItsAssertion() {
        await().atMost(Duration.ofSeconds(5)).until(() -> this.receiverStream.getStreamId() != null);
        assertThat(transmitter.streams()).hasSize(1);
        assertThat(this.httpClient).isInstanceOf(RestClientSsfHttpClient.class);

        String first = queueSet("session-1");
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.acknowledgedSets().contains(first));
        assertThat(this.handledSets).contains("session-1");

        // a token that is no longer valid is replaced with one for a new assertion: the
        // transmitter takes an assertion only once
        int tokenRequests = transmitter.tokenRequests();
        transmitter.expireAccessTokens();
        String second = queueSet("session-2");
        await().atMost(Duration.ofSeconds(5)).until(() -> transmitter.acknowledgedSets().contains(second));
        assertThat(transmitter.tokenRequests()).isGreaterThan(tokenRequests);
        assertThat(transmitter.clientAuthenticationFailures()).isEmpty();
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
            return Files.createTempDirectory("easyssf-private-key-jwt");
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static KeyPair rsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String pem(KeyPair keyPair) {
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(keyPair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class PrivateKeyJwtApplication {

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
