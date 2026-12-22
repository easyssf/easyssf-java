package org.easyssf.receiver.transmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.http.JdkSsfHttpClient;
import org.easyssf.receiver.http.SsfHttpClient;
import org.easyssf.receiver.poll.SsfPoller;
import org.easyssf.receiver.push.SsfPushHandler;
import org.easyssf.receiver.push.SsfPushResponse;
import org.easyssf.receiver.set.InMemorySsfJtiDedupStore;
import org.easyssf.receiver.set.IssuerRoutingSsfSetVerifier;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.receiver.stream.SsfReceiverStream;
import org.easyssf.receiver.stream.SsfStreamClient;
import org.easyssf.receiver.stream.SsfStreamRegistrar;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import com.nimbusds.jwt.JWTClaimsSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;

/**
 * A receiver with two transmitters, assembled by hand: SETs are verified by the
 * transmitter that issued them, and each transmitter authenticates with its own header.
 */
class SsfRemoteTransmittersTests {

    private static final TestTransmitter keycloak = new TestTransmitter();

    private static final TestTransmitter okta = new TestTransmitter();

    private final SsfHttpClient httpClient = new JdkSsfHttpClient();

    @AfterAll
    static void stopTransmitters() {
        keycloak.close();
        okta.close();
    }

    @Test
    void verifiesSetsOfEveryTransmitterByIssuer() {
        SsfRemoteTransmitters transmitters = transmitters();
        assertThat(transmitters.verifier().verify(set(keycloak)).iss()).isEqualTo(keycloak.issuer());
        assertThat(transmitters.verifier().verify(set(okta)).iss()).isEqualTo(okta.issuer());
        assertThat(transmitters.verifier()).isInstanceOf(IssuerRoutingSsfSetVerifier.class);
    }

    @Test
    void rejectsSetsOfUnknownIssuersAndGarbage() {
        SsfRemoteTransmitters transmitters = transmitters();
        TestTransmitter stranger = new TestTransmitter();
        try {
            assertThatThrownBy(() -> transmitters.verifier().verify(set(stranger)))
                .isInstanceOf(SsfSetVerificationException.class)
                .extracting("errorCode")
                .isEqualTo(SsfSetVerificationException.INVALID_ISSUER);
            assertThatThrownBy(() -> transmitters.verifier().verify("not a jwt"))
                .isInstanceOf(SsfSetVerificationException.class)
                .extracting("errorCode")
                .isEqualTo(SsfSetVerificationException.INVALID_REQUEST);
            // a SET without an issuer is not a SET (RFC 8417 requires iss):
            // invalid_request,
            // not invalid_issuer, which is for an issuer the receiver does not know
            String withoutIssuer = keycloak.signSet(keycloak.setClaims("CaepSessionRevoked", opaque("session-1"))
                .issuer(null)
                .audience(TestTransmitter.AUDIENCE)
                .build());
            assertThatThrownBy(() -> transmitters.verifier().verify(withoutIssuer))
                .isInstanceOf(SsfSetVerificationException.class)
                .extracting("errorCode")
                .isEqualTo(SsfSetVerificationException.INVALID_REQUEST);
        }
        finally {
            stranger.close();
        }
    }

    @Test
    void pushAuthenticatesEveryTransmitterWithItsOwnHeader() {
        SsfRemoteTransmitters transmitters = transmitters();
        SsfSetProcessor processor = new SsfSetProcessor(transmitters.verifier(), new InMemorySsfJtiDedupStore(10),
                List.of((SsfEventHandler) (eventContext) -> {
                }));
        SsfPushHandler pushHandler = new SsfPushHandler(processor, transmitters::pushAuthorizationHeader);
        assertThat(pushHandler.handle("Bearer keycloak-secret", set(keycloak).getBytes()).status()).isEqualTo(202);
        assertThat(pushHandler.handle("Bearer okta-secret", set(keycloak).getBytes()).status()).isEqualTo(401);
        assertThat(pushHandler.handle(null, set(keycloak).getBytes()).status()).isEqualTo(401);
        // okta expects no header
        assertThat(pushHandler.handle(null, set(okta).getBytes()).status()).isEqualTo(202);
        SsfPushResponse garbage = pushHandler.handle(null, "not a jwt".getBytes());
        assertThat(garbage.status()).isEqualTo(400);
    }

    @Test
    void looksUpTransmittersByNameAndIssuer() {
        SsfRemoteTransmitters transmitters = transmitters();
        assertThat(transmitters.all()).extracting(SsfRemoteTransmitter::getName).containsExactly("keycloak", "okta");
        assertThat(transmitters.get("okta")).get().extracting(SsfRemoteTransmitter::getIssuer).isEqualTo(okta.issuer());
        assertThat(transmitters.byIssuer(keycloak.issuer())).get()
            .extracting(SsfRemoteTransmitter::getName)
            .isEqualTo("keycloak");
        assertThat(transmitters.get("auth0")).isEmpty();
        assertThat(transmitters.primary()).isEmpty();
        assertThat(transmitters.streamVerification(okta.issuer())).isNotNull();
        assertThat(transmitters.streamVerification("https://other.example")).isNull();
    }

    @Test
    void transmitterIsResponsibleForItsOwnIssuerUnlessGivenOthers() {
        SsfRemoteTransmitters transmitters = transmitters();
        assertThat(transmitters.subjectIssuers(keycloak.issuer())).containsExactly(keycloak.issuer());
        assertThat(transmitters.subjectIssuers("https://other.example")).isEmpty();
        assertThat(transmitters.subjectIssuers(null)).isEmpty();
        SsfTransmitterMetadataResolver metadataResolver = new SsfTransmitterMetadataResolver(okta.issuer(), null,
                this.httpClient);
        SsfRemoteTransmitter service = SsfRemoteTransmitter.builder("okta", okta.issuer())
            .metadataResolver(metadataResolver)
            .verifier(new NimbusSsfSetVerifier(okta.issuer(), () -> metadataResolver.resolve().jwksUri().toString(),
                    this.httpClient))
            .subjectIssuers(List.of("https://tokens.example", ""))
            .build();
        assertThat(service.getSubjectIssuers()).containsExactly(okta.issuer(), "https://tokens.example");
    }

    /**
     * Two tenants with an identity provider each: the one of a tenant is not responsible
     * for the users of the other, whatever it writes into the subject of an event.
     */
    @Test
    void handlersAreToldTheIssuersTheTransmitterOfASetIsResponsibleFor() {
        SsfRemoteTransmitters transmitters = transmitters();
        List<Set<String>> issuers = new ArrayList<>();
        SsfSetProcessor processor = new SsfSetProcessor(transmitters.verifier(), null,
                List.of((SsfEventHandler) (eventContext) -> issuers.add(eventContext.subjectIssuers())));
        processor.process(set(keycloak));
        processor.setSubjectIssuers(transmitters::subjectIssuers);
        processor.process(set(okta));
        processor.setSubjectIssuers((issuer) -> List.of("https://tokens.example"));
        processor.process(set(okta));
        assertThat(issuers).containsExactly(Set.of(keycloak.issuer()), Set.of(okta.issuer()),
                Set.of(okta.issuer(), "https://tokens.example"));
    }

    /**
     * Stopping is for every part and every transmitter: a poller that fails to stop does
     * not keep its registrar or the other transmitters running.
     */
    @Test
    void pollerThatFailsToStopDoesNotKeepTheOthersFromStopping() {
        List<String> stopped = new ArrayList<>();
        SsfRemoteTransmitter failing = stoppable("keycloak", keycloak, stopped, true);
        SsfRemoteTransmitter fine = stoppable("okta", okta, stopped, false);
        SsfRemoteTransmitters transmitters = new SsfRemoteTransmitters(List.of(failing, fine));
        transmitters.start();
        assertThat(failing.getStreamRegistrar().isRunning()).isTrue();
        assertThat(fine.getStreamRegistrar().isRunning()).isTrue();

        assertThatCode(transmitters::stop).doesNotThrowAnyException();

        assertThat(stopped).containsExactly("poller of keycloak", "poller of okta");
        assertThat(failing.getStreamRegistrar().isRunning()).isFalse();
        assertThat(fine.getStreamRegistrar().isRunning()).isFalse();
    }

    private SsfRemoteTransmitter stoppable(String name, TestTransmitter transmitter, List<String> stopped,
            boolean failing) {
        SsfTransmitterMetadataResolver metadataResolver = new SsfTransmitterMetadataResolver(transmitter.issuer(), null,
                this.httpClient);
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(), transmitter::jwksUri,
                this.httpClient);
        SsfReceiverStream receiverStream = new SsfReceiverStream();
        // no token the transmitter takes: the registrar keeps trying until it is stopped
        SsfStreamClient streamClient = new SsfStreamClient(this.httpClient, () -> "no-token", metadataResolver);
        SsfStreamRegistrar registrar = SsfStreamRegistrar.forManagedStream(streamClient, receiverStream,
                SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        SsfPoller poller = new SsfPoller(this.httpClient, () -> "no-token", () -> null,
                new SsfSetProcessor(verifier, null, List.of())) {

            @Override
            public void stop() {
                stopped.add("poller of " + name);
                if (failing) {
                    throw new IllegalStateException("the poller of " + name + " does not stop");
                }
            }

        };
        return SsfRemoteTransmitter.builder(name, transmitter.issuer())
            .metadataResolver(metadataResolver)
            .verifier(verifier)
            .streamClient(streamClient)
            .receiverStream(receiverStream)
            .streamRegistrar(registrar)
            .poller(poller, false)
            .build();
    }

    @Test
    void primaryIsTheOnlyOrTheDefaultTransmitter() {
        SsfRemoteTransmitter only = transmitter("okta", okta, null);
        assertThat(new SsfRemoteTransmitters(List.of(only)).primary()).contains(only);
        SsfRemoteTransmitter dflt = transmitter(SsfRemoteTransmitter.DEFAULT_NAME, keycloak, null);
        assertThat(new SsfRemoteTransmitters(List.of(only, dflt)).primary()).contains(dflt);
    }

    @Test
    void rejectsDuplicateNamesAndIssuers() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new SsfRemoteTransmitters(
                    List.of(transmitter("a", keycloak, null), transmitter("a", okta, null))))
            .withMessageContaining("named 'a'");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new SsfRemoteTransmitters(
                    List.of(transmitter("a", keycloak, null), transmitter("b", keycloak, null))))
            .withMessageContaining("same issuer");
        assertThatIllegalArgumentException().isThrownBy(() -> new SsfRemoteTransmitters(List.of()));
    }

    private SsfRemoteTransmitters transmitters() {
        return new SsfRemoteTransmitters(
                List.of(transmitter("keycloak", keycloak, "Bearer keycloak-secret"), transmitter("okta", okta, null)));
    }

    private SsfRemoteTransmitter transmitter(String name, TestTransmitter transmitter, String pushHeader) {
        SsfTransmitterMetadataResolver metadataResolver = new SsfTransmitterMetadataResolver(transmitter.issuer(), null,
                this.httpClient);
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(),
                () -> metadataResolver.resolve().jwksUri().toString(), this.httpClient);
        verifier.setExpectedAudience(TestTransmitter.AUDIENCE);
        return SsfRemoteTransmitter.builder(name, transmitter.issuer())
            .metadataResolver(metadataResolver)
            .verifier(verifier)
            .pushAuthorizationHeader(pushHeader)
            .build();
    }

    private static String set(TestTransmitter transmitter) {
        JWTClaimsSet claims = transmitter.setClaims("CaepSessionRevoked", opaque("session-1"))
            .audience(TestTransmitter.AUDIENCE)
            .build();
        return transmitter.signSet(claims);
    }

}
