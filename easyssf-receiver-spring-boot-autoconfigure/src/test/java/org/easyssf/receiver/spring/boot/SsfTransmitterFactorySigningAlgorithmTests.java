package org.easyssf.receiver.spring.boot;

import java.net.URI;
import java.util.List;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.receiver.http.JdkSsfHttpClient;
import org.easyssf.receiver.http.SsfHttpClient;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.receiver.stream.SsfReceiverStream;
import org.easyssf.receiver.stream.SsfStreamClient;
import org.easyssf.receiver.stream.SsfStreamRegistrar;
import org.easyssf.receiver.transmitter.SsfTransmitter;
import org.easyssf.receiver.transmitter.SsfTransmitterMetadataResolver;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.easyssf.core.event.SsfSubjectIdentifiers.opaque;

/**
 * The signing algorithm of a stream the receiver manages
 * ({@code stream.set-signing-algorithms}, proposed for SSF 1.1,
 * openid/sharedsignals#355): what {@link SsfTransmitterFactory} asks the transmitter for
 * and what the verifier it builds requires of a SET.
 */
class SsfTransmitterFactorySigningAlgorithmTests {

    private static final TestTransmitter transmitter = new TestTransmitter();

    private final SsfHttpClient http = new JdkSsfHttpClient();

    private final SsfReceiverStream receiverStream = new SsfReceiverStream();

    @BeforeEach
    void setUp() {
        transmitter.reset();
        transmitter.setSetSigningAlgs("RS256", "PS256");
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
    }

    @Test
    void signingAlgorithmAskedForHasToBeAmongTheAcceptedOnes() {
        SsfTransmitterProperties properties = properties("ES256");
        SsfTransmitterMetadataResolver metadataResolver = metadataResolver(properties);
        assertThatExceptionOfType(InvalidConfigurationPropertyValueException.class)
            .isThrownBy(() -> registrar(properties, metadataResolver))
            .withMessageContaining("easyssf.receiver.stream.set-signing-algorithms")
            .withMessageContaining("easyssf.receiver.set-validation.accepted-algorithms");
    }

    @Test
    void setsAreLeftToTheRedeliveryUntilTheStreamIsRegisteredAndHeldToItsSigningAlgorithmAfterwards() {
        SsfTransmitterProperties properties = properties("PS256");
        SsfTransmitterMetadataResolver metadataResolver = metadataResolver(properties);
        NimbusSsfSetVerifier verifier = SsfTransmitterFactory.verifier(SsfTransmitter.DEFAULT_NAME, properties,
                this.http, metadataResolver, this.receiverStream);

        // not registered yet: the algorithm of the stream is not known
        assertThatExceptionOfType(SsfTransmitterUnavailableException.class)
            .isThrownBy(() -> verifier.verify(set("PS256")));

        assertThat(registrar(properties, metadataResolver).register().setSigningAlg()).isEqualTo("PS256");
        // RS256 is among the accepted algorithms, but not what the stream is signed with
        assertThatExceptionOfType(SsfSetVerificationException.class).isThrownBy(() -> verifier.verify(set("RS256")))
            .satisfies((ex) -> assertThat(ex.getErrorCode()).isEqualTo(SsfSetVerificationException.INVALID_KEY));
        assertThat(verifier.verify(set("PS256"))).isNotNull();
    }

    @Test
    void streamLookedUpByItsIdentifierIsHeldToTheSigningAlgorithmTheTransmitterTells() {
        SsfTransmitterProperties properties = properties();
        properties.getStream().setManagement(SsfTransmitterProperties.Stream.Management.TRANSMITTER);
        properties.getStream()
            .setId((String) transmitter
                .addStream(SsfStreamConfiguration.poll(List.of("CaepSessionRevoked"), null).claims())
                .get("stream_id"));
        SsfTransmitterMetadataResolver metadataResolver = metadataResolver(properties);
        NimbusSsfSetVerifier verifier = SsfTransmitterFactory.verifier(SsfTransmitter.DEFAULT_NAME, properties,
                this.http, metadataResolver, this.receiverStream);
        // the transmitter selected RS256, the first one it supports
        assertThat(registrar(properties, metadataResolver).register().setSigningAlg()).isEqualTo("RS256");
        assertThatExceptionOfType(SsfSetVerificationException.class).isThrownBy(() -> verifier.verify(set("PS256")));
        assertThat(verifier.verify(set("RS256"))).isNotNull();
    }

    private SsfStreamRegistrar registrar(SsfTransmitterProperties properties,
            SsfTransmitterMetadataResolver metadataResolver) {
        SsfStreamClient streamClient = SsfTransmitterFactory.streamClient(this.http, () -> TestTransmitter.ACCESS_TOKEN,
                metadataResolver);
        return SsfTransmitterFactory.streamRegistrar(SsfTransmitter.DEFAULT_NAME, properties, streamClient,
                this.receiverStream, metadataResolver);
    }

    private SsfTransmitterMetadataResolver metadataResolver(SsfTransmitterProperties properties) {
        return SsfTransmitterFactory.metadataResolver(SsfTransmitter.DEFAULT_NAME, properties, this.http);
    }

    private static SsfTransmitterProperties properties(String... setSigningAlgorithms) {
        SsfTransmitterProperties properties = new SsfTransmitterProperties();
        properties.setTransmitterIssuer(transmitter.issuer());
        properties.setTransmitterJwksUrl(URI.create(transmitter.jwksUri()));
        properties.setExpectedAudience(TestTransmitter.AUDIENCE);
        properties.setDeliveryMethod(SsfDeliveryMethod.POLL);
        properties.getStream().setManagement(SsfTransmitterProperties.Stream.Management.RECEIVER);
        properties.getStream().setEventsRequested(List.of("CaepSessionRevoked"));
        properties.getStream().setSetSigningAlgorithms(List.of(setSigningAlgorithms));
        return properties;
    }

    private static String set(String algorithm) {
        return transmitter.signSet(algorithm, transmitter.setClaims("CaepSessionRevoked", opaque("session-1")).build());
    }

}
