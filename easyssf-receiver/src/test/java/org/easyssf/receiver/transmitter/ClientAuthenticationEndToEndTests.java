package org.easyssf.receiver.transmitter;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import javax.net.ssl.SSLContext;

import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.http.JdkSsfHttpClient;
import org.easyssf.receiver.http.SsfHttpClient;
import org.easyssf.receiver.poll.SsfPoller;
import org.easyssf.receiver.set.InMemorySsfJtiDedupStore;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.stream.SsfStreamClient;
import org.easyssf.test.TestTlsIdentity;
import org.easyssf.test.TestTransmitter;
import org.easyssf.test.TestTransmitter.MetadataLocation;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.easyssf.core.event.SsfSubjectIdentifiers.opaque;

/**
 * A receiver that authenticates at the token endpoint without a secret, from the token
 * request to an acknowledged SET: with a signed assertion ({@code private_key_jwt}, RFC
 * 7523), with an assertion the platform issued for it (a Kubernetes service account
 * token) and with its certificate ({@code tls_client_auth}, RFC 8705), which the access
 * token is bound to. The transmitter verifies the assertion and the certificate, which
 * the tests of the token provider and of the HTTP client only look at from the side of
 * the receiver.
 */
class ClientAuthenticationEndToEndTests {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final String CLUSTER = "https://kubernetes.default.svc.cluster.local";

    private static final String SERVICE_ACCOUNT = "system:serviceaccount:apps:ssf-receiver";

    private static TestTlsIdentity transmitterIdentity;

    private static TestTlsIdentity receiverIdentity;

    private static TestTlsIdentity strangerIdentity;

    private static TestTransmitter transmitter;

    private static TestTransmitter tlsTransmitter;

    private final List<String> handled = new ArrayList<>();

    /** the transmitters count the tokens they issued across the tests */
    private int tokenRequestsBefore;

    @BeforeAll
    static void startTransmitters(@TempDir Path directory) {
        transmitterIdentity = TestTlsIdentity.create(directory, "transmitter");
        receiverIdentity = TestTlsIdentity.create(directory, "receiver");
        strangerIdentity = TestTlsIdentity.create(directory, "stranger");
        transmitter = new TestTransmitter();
        // trusts the receiver, not the stranger
        tlsTransmitter = new TestTransmitter(MetadataLocation.SSF, transmitterIdentity.sslContext(receiverIdentity));
        tlsTransmitter.requireClientCertificate(receiverIdentity.certificate());
    }

    @AfterAll
    static void stopTransmitters() {
        transmitter.close();
        tlsTransmitter.close();
    }

    @BeforeEach
    void reset() {
        transmitter.reset();
        tlsTransmitter.reset();
        this.tokenRequestsBefore = transmitter.tokenRequests() + tlsTransmitter.tokenRequests();
    }

    // ---- private_key_jwt

    @Test
    void assertionSignedWithAnotherKeyThanTheOneOfTheClientIsRefused() throws Exception {
        transmitter.requirePrivateKeyJwt(publicKey(keyPair("RSA", 2048), "key-1"));
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(new JdkSsfHttpClient(), tokenUri(transmitter), TestTransmitter.CLIENT_ID,
                    keyPair("RSA", 2048).getPrivate(), "key-1");
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(tokenProvider::getAccessToken);
        assertThat(transmitter.clientAuthenticationFailures())
            .containsExactly("The client assertion is not signed with a key of the client");
        assertThat(tokenRequests(transmitter)).isZero();
    }

    @Test
    void transmitterThatKnowsNoKeyOfTheClientRefusesEveryAssertion() throws Exception {
        // without arguments: has to compile next to the overloads for keys and for
        // certificates
        transmitter.requirePrivateKeyJwt();
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(new JdkSsfHttpClient(), tokenUri(transmitter), TestTransmitter.CLIENT_ID,
                    keyPair("RSA", 2048).getPrivate(), "key-1");
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(tokenProvider::getAccessToken);
        assertThat(transmitter.clientAuthenticationFailures())
            .containsExactly("The client assertion is not signed with a key of the client");
        assertThat(tokenRequests(transmitter)).isZero();
    }

    @Test
    void expiredAssertionAndAssertionForAnotherAudienceAreRefused() throws Exception {
        KeyPair keyPair = keyPair("RSA", 2048);
        transmitter.requirePrivateKeyJwt(publicKey(keyPair, "key-1"));
        ClientCredentialsSsfTransmitterTokenProvider late = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(new JdkSsfHttpClient(), tokenUri(transmitter), TestTransmitter.CLIENT_ID,
                    keyPair.getPrivate(), "key-1");
        late.setClock(Clock.fixed(Instant.now().minus(Duration.ofHours(1)), ZoneOffset.UTC));
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(late::getAccessToken);

        ClientCredentialsSsfTransmitterTokenProvider elsewhere = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(new JdkSsfHttpClient(), tokenUri(transmitter), TestTransmitter.CLIENT_ID,
                    keyPair.getPrivate(), "key-1");
        elsewhere.setClientAssertionAudience("https://other.example/token");
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(elsewhere::getAccessToken);

        assertThat(transmitter.clientAuthenticationFailures()).containsExactly("The client assertion is expired",
                "aud of the client assertion must be the token endpoint or the issuer");
    }

    @Test
    void clientWithASecretIsRefusedWhereAnAssertionIsRequired() throws Exception {
        transmitter.requirePrivateKeyJwt(publicKey(keyPair("RSA", 2048), "key-1"));
        ClientCredentialsSsfTransmitterTokenProvider secret = new ClientCredentialsSsfTransmitterTokenProvider(
                new JdkSsfHttpClient(), tokenUri(transmitter), TestTransmitter.CLIENT_ID,
                TestTransmitter.CLIENT_SECRET);
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(secret::getAccessToken);
    }

    @Test
    void receiverWithAnRsaKeyRegistersItsStreamAndPolls() throws Exception {
        KeyPair keyPair = keyPair("RSA", 2048);
        transmitter.requirePrivateKeyJwt(publicKey(keyPair, "key-1"));
        SsfHttpClient http = new JdkSsfHttpClient();
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(http, tokenUri(transmitter), TestTransmitter.CLIENT_ID, keyPair.getPrivate(), "key-1");

        registersItsStreamAndPolls(transmitter, http, tokenProvider);

        // the transmitter takes every assertion once: a new one is signed for a new token
        transmitter.expireAccessTokens();
        tokenProvider.invalidate();
        assertThat(tokenProvider.getAccessToken()).isNotEqualTo(TestTransmitter.ACCESS_TOKEN);
        assertThat(tokenRequests(transmitter)).isEqualTo(2);
        assertThat(transmitter.clientAuthenticationFailures()).isEmpty();
    }

    @Test
    void receiverWithAnEcKeyRegistersItsStreamAndPolls() throws Exception {
        KeyPair keyPair = keyPair("EC", 384);
        transmitter.requirePrivateKeyJwt(publicKey(keyPair("RSA", 2048), "other"), publicKey(keyPair, "key-ec"));
        SsfHttpClient http = new JdkSsfHttpClient();
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(http, tokenUri(transmitter), TestTransmitter.CLIENT_ID, keyPair.getPrivate(), "key-ec");

        registersItsStreamAndPolls(transmitter, http, tokenProvider);
        assertThat(transmitter.clientAuthenticationFailures()).isEmpty();
    }

    // ---- private_key_jwt for a server that finds the key by its certificate (Entra ID)

    @Test
    void assertionThatDoesNotNameTheCertificateOfTheClientIsRefused() {
        transmitter.requirePrivateKeyJwt(receiverIdentity.certificate());
        // signed with the right key, but only a kid tells which
        ClientCredentialsSsfTransmitterTokenProvider withKeyId = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(new JdkSsfHttpClient(), tokenUri(transmitter), TestTransmitter.CLIENT_ID,
                    receiverIdentity.privateKey(), "receiver");
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(withKeyId::getAccessToken);

        // a certificate the client has not registered, with its key
        ClientCredentialsSsfTransmitterTokenProvider stranger = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(new JdkSsfHttpClient(), tokenUri(transmitter), TestTransmitter.CLIENT_ID,
                    strangerIdentity.privateKey(), null);
        stranger.setClientAssertionCertificate(strangerIdentity.certificate());
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(stranger::getAccessToken);

        assertThat(transmitter.clientAuthenticationFailures()).containsExactly(
                "The client assertion does not name a certificate of the client in its x5t#S256 header",
                "The client assertion does not name a certificate of the client in its x5t#S256 header");
        assertThat(tokenRequests(transmitter)).isZero();
    }

    @Test
    void receiverThatNamesItsCertificateRegistersItsStreamAndPolls() throws Exception {
        transmitter.requirePrivateKeyJwt(strangerIdentity.certificate(), receiverIdentity.certificate());
        SsfHttpClient http = new JdkSsfHttpClient();
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withPrivateKeyJwt(http, tokenUri(transmitter), TestTransmitter.CLIENT_ID, receiverIdentity.privateKey(),
                    null);
        tokenProvider.setClientAssertionCertificate(receiverIdentity.certificate());

        registersItsStreamAndPolls(transmitter, http, tokenProvider);
        assertThat(transmitter.clientAuthenticationFailures()).isEmpty();
    }

    // ---- an assertion of the platform, such as a Kubernetes service account token

    @Test
    void assertionOfAnotherWorkloadOrAnotherPlatformIsRefused(@TempDir Path directory) throws Exception {
        RSAKey cluster = TestTransmitter.generateKey(2048, "cluster-key");
        transmitter.requireClientAssertion(CLUSTER, SERVICE_ACCOUNT, cluster.toPublicJWK());
        Path tokenFile = directory.resolve("token");
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withClientAssertion(new JdkSsfHttpClient(), tokenUri(transmitter), null,
                    new FileSsfClientAssertionProvider(tokenFile));
        Instant expiresAt = Instant.now().plusSeconds(600);

        // the token of another service account of the cluster
        Files.writeString(tokenFile,
                transmitter.signClientAssertion(cluster, CLUSTER, "system:serviceaccount:default:other", expiresAt));
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(tokenProvider::getAccessToken);
        // the right names, signed by another cluster
        Files.writeString(tokenFile, transmitter.signClientAssertion(TestTransmitter.generateKey(2048, "cluster-key"),
                CLUSTER, SERVICE_ACCOUNT, expiresAt));
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(tokenProvider::getAccessToken);
        // a token the platform issued for another audience than the transmitter
        Files.writeString(tokenFile,
                TestTransmitter.sign(cluster, JOSEObjectType.JWT,
                        new JWTClaimsSet.Builder().issuer(CLUSTER)
                            .subject(SERVICE_ACCOUNT)
                            .audience("https://kubernetes.default.svc")
                            .expirationTime(Date.from(expiresAt))
                            .build()));
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(tokenProvider::getAccessToken);

        assertThat(transmitter.clientAuthenticationFailures()).containsExactly(
                "iss and sub of the client assertion must be " + CLUSTER + " and " + SERVICE_ACCOUNT,
                "The client assertion is not signed with a key of " + CLUSTER,
                "aud of the client assertion must be the token endpoint or the issuer");
        assertThat(tokenRequests(transmitter)).isZero();
    }

    @Test
    void expiredAssertionOfThePlatformIsRefusedUntilThePlatformReplacesIt(@TempDir Path directory) throws Exception {
        RSAKey cluster = TestTransmitter.generateKey(2048, "cluster-key");
        transmitter.requireClientAssertion(CLUSTER, SERVICE_ACCOUNT, cluster.toPublicJWK());
        Path tokenFile = directory.resolve("token");
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withClientAssertion(new JdkSsfHttpClient(), tokenUri(transmitter), TestTransmitter.CLIENT_ID,
                    new FileSsfClientAssertionProvider(tokenFile));

        Files.writeString(tokenFile,
                transmitter.signClientAssertion(cluster, CLUSTER, SERVICE_ACCOUNT, Instant.now().minusSeconds(60)));
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(tokenProvider::getAccessToken);
        assertThat(transmitter.clientAuthenticationFailures()).containsExactly("The client assertion is expired");

        // the kubelet writes a new token into the file, the receiver reads it for the
        // next request
        Files.writeString(tokenFile,
                transmitter.signClientAssertion(cluster, CLUSTER, SERVICE_ACCOUNT, Instant.now().plusSeconds(600)));
        assertThat(tokenProvider.getAccessToken()).isEqualTo(TestTransmitter.ACCESS_TOKEN);
        assertThat(tokenRequests(transmitter)).isEqualTo(1);
    }

    @Test
    void receiverWithAnAssertionOfThePlatformRegistersItsStreamAndPolls(@TempDir Path directory) throws Exception {
        RSAKey cluster = TestTransmitter.generateKey(2048, "cluster-key");
        transmitter.requireClientAssertion(CLUSTER, SERVICE_ACCOUNT, cluster.toPublicJWK());
        Path tokenFile = Files.writeString(directory.resolve("token"),
                transmitter.signClientAssertion(cluster, CLUSTER, SERVICE_ACCOUNT, Instant.now().plusSeconds(600)));
        SsfHttpClient http = new JdkSsfHttpClient();
        // no client id: the assertion tells the client
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withClientAssertion(http, tokenUri(transmitter), null, new FileSsfClientAssertionProvider(tokenFile));

        registersItsStreamAndPolls(transmitter, http, tokenProvider);

        // the token of the platform is presented again until the platform replaces it
        transmitter.expireAccessTokens();
        tokenProvider.invalidate();
        assertThat(tokenProvider.getAccessToken()).isNotEqualTo(TestTransmitter.ACCESS_TOKEN);
        assertThat(tokenRequests(transmitter)).isEqualTo(2);
        assertThat(transmitter.clientAuthenticationFailures()).isEmpty();
    }

    // ---- mutual TLS

    @Test
    void clientWithoutCertificateGetsNoToken() {
        SsfHttpClient http = httpClient(TestTlsIdentity.trusting(transmitterIdentity));
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withTlsClientAuthentication(http, tokenUri(tlsTransmitter), TestTransmitter.CLIENT_ID);
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(tokenProvider::getAccessToken);
        assertThat(tlsTransmitter.clientAuthenticationFailures())
            .containsExactly("The client presented no certificate");
        assertThat(tokenRequests(tlsTransmitter)).isZero();
    }

    @Test
    void clientWithACertificateTheTransmitterDoesNotTrustGetsNoToken() {
        SsfHttpClient http = httpClient(strangerIdentity.sslContext(transmitterIdentity));
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withTlsClientAuthentication(http, tokenUri(tlsTransmitter), TestTransmitter.CLIENT_ID);
        // the handshake fails, no request reaches the token endpoint
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class).isThrownBy(tokenProvider::getAccessToken);
        assertThat(tokenRequests(tlsTransmitter)).isZero();
    }

    @Test
    void accessTokenIsOfNoUseToAClientWithoutTheCertificateItIsBoundTo() {
        SsfHttpClient withCertificate = httpClient(receiverIdentity.sslContext(transmitterIdentity));
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withTlsClientAuthentication(withCertificate, tokenUri(tlsTransmitter), TestTransmitter.CLIENT_ID);
        assertThat(tokenProvider.getAccessToken()).isEqualTo(TestTransmitter.ACCESS_TOKEN);

        // RFC 8705, section 3: stream management needs the client that got the token
        SsfHttpClient withoutCertificate = httpClient(TestTlsIdentity.trusting(transmitterIdentity));
        SsfStreamClient streams = new SsfStreamClient(withoutCertificate, tokenProvider,
                new SsfTransmitterMetadataResolver(tlsTransmitter.issuer(), null, withoutCertificate));
        assertThatExceptionOfType(RuntimeException.class)
            .isThrownBy(() -> streams.createStream(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null)));
        assertThat(tlsTransmitter.streams()).isEmpty();
        assertThat(tlsTransmitter.clientAuthenticationFailures())
            .contains("The access token is bound to a certificate the client did not present at streams");
    }

    @Test
    void receiverWithACertificateRegistersItsStreamAndPolls() {
        SsfHttpClient http = httpClient(receiverIdentity.sslContext(transmitterIdentity));
        ClientCredentialsSsfTransmitterTokenProvider tokenProvider = ClientCredentialsSsfTransmitterTokenProvider
            .withTlsClientAuthentication(http, tokenUri(tlsTransmitter), TestTransmitter.CLIENT_ID);

        registersItsStreamAndPolls(tlsTransmitter, http, tokenProvider);
        assertThat(tlsTransmitter.clientAuthenticationFailures()).isEmpty();
    }

    /**
     * What a receiver does with its access token: creates its stream, polls the endpoint
     * the transmitter names, verifies the SET with the keys of the transmitter and
     * acknowledges it.
     */
    private void registersItsStreamAndPolls(TestTransmitter transmitter, SsfHttpClient http,
            SsfTransmitterTokenProvider tokenProvider) {
        SsfTransmitterMetadataResolver metadata = new SsfTransmitterMetadataResolver(transmitter.issuer(), null, http);
        SsfStreamClient streams = new SsfStreamClient(http, tokenProvider, metadata);
        SsfStreamConfiguration stream = streams
            .createStream(SsfStreamRequest.poll(List.of("CaepSessionRevoked"), "end to end"));
        assertThat(transmitter.streams()).hasSize(1);
        assertThat(stream.deliveryEndpointUrl()).isEqualTo(URI.create(transmitter.pollUri()));

        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(),
                () -> metadata.resolve().jwksUri().toString(), http);
        verifier.setExpectedAudience(stream.audience().get(0));
        SsfSetProcessor processor = new SsfSetProcessor(verifier, new InMemorySsfJtiDedupStore(10),
                List.of((SsfEventHandler) (eventContext) -> this.handled.add(eventContext.eventToken().jti())));
        SsfPoller poller = new SsfPoller(http, tokenProvider, stream::deliveryEndpointUrl, processor);

        JWTClaimsSet set = transmitter.setClaims("CaepSessionRevoked", opaque("session-1"))
            .audience(stream.audience())
            .build();
        transmitter.queueSet(transmitter.signSet(set));
        assertThat(poller.pollNow()).isEqualTo(1);
        assertThat(this.handled).containsExactly(set.getJWTID());
        assertThat(transmitter.acknowledgedSets()).containsExactly(set.getJWTID());
        assertThat(tokenRequests(transmitter)).isEqualTo(1);
    }

    /**
     * @return the tokens the transmitter issued in this test, each test uses one of the
     * two transmitters
     */
    private int tokenRequests(TestTransmitter used) {
        assertThat(used).isIn(transmitter, tlsTransmitter);
        return transmitter.tokenRequests() + tlsTransmitter.tokenRequests() - this.tokenRequestsBefore;
    }

    private static SsfHttpClient httpClient(SSLContext sslContext) {
        return new JdkSsfHttpClient(TIMEOUT, TIMEOUT, sslContext);
    }

    private static URI tokenUri(TestTransmitter transmitter) {
        return URI.create(transmitter.tokenUri());
    }

    private static KeyPair keyPair(String algorithm, int size) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
        generator.initialize(size);
        return generator.generateKeyPair();
    }

    private static com.nimbusds.jose.jwk.JWK publicKey(KeyPair keyPair, String keyId) {
        if (keyPair.getPublic() instanceof RSAPublicKey rsa) {
            return new RSAKey.Builder(rsa).keyID(keyId).build();
        }
        return new ECKey.Builder(Curve.P_384, (ECPublicKey) keyPair.getPublic()).keyID(keyId).build();
    }

}
