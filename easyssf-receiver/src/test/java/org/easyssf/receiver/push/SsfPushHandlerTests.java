package org.easyssf.receiver.push;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.easyssf.core.subject.SsfSubject;
import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.receiver.http.JdkSsfHttpClient;
import org.easyssf.receiver.http.SsfHttpClient;
import org.easyssf.receiver.set.InMemorySsfJtiDedupStore;
import org.easyssf.receiver.set.IssuerRoutingSsfSetVerifier;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.receiver.set.SsfSetVerifier;
import org.easyssf.receiver.transmitter.SsfTransmitterMetadataResolver;
import org.easyssf.test.TestTransmitter;
import org.easyssf.test.TestTransmitter.MetadataLocation;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.util.JSONObjectUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.complex;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.issSub;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;

/**
 * A receiver assembled by hand, the way an application without a framework integration
 * would do it.
 */
class SsfPushHandlerTests {

    private static final String AUTHORIZATION = "Bearer push-secret";

    private static final TestTransmitter transmitter = new TestTransmitter();

    private final List<SsfSubject> revoked = new ArrayList<>();

    private final List<RuntimeException> failures = new ArrayList<>();

    private SsfPushHandler pushHandler;

    @BeforeEach
    void setUp() {
        this.pushHandler = pushHandler(transmitter);
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
    }

    private SsfPushHandler pushHandler(TestTransmitter transmitter) {
        SsfHttpClient httpClient = new JdkSsfHttpClient();
        SsfTransmitterMetadataResolver metadataResolver = new SsfTransmitterMetadataResolver(transmitter.issuer(), null,
                httpClient);
        NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(transmitter.issuer(),
                () -> metadataResolver.resolve().jwksUri().toString(), httpClient);
        verifier.setExpectedAudience(TestTransmitter.AUDIENCE);
        SsfEventHandler handler = (eventContext) -> {
            if (!this.failures.isEmpty()) {
                throw this.failures.remove(0);
            }
            if (eventContext.hasEvent("CaepSessionRevoked")) {
                this.revoked.add(eventContext.subjectFor("CaepSessionRevoked"));
            }
        };
        SsfSetProcessor processor = new SsfSetProcessor(verifier, new InMemorySsfJtiDedupStore(100), List.of(handler));
        return new SsfPushHandler(processor, AUTHORIZATION);
    }

    @Test
    void acceptsAndHandlesSet() {
        SsfPushResponse response = push(AUTHORIZATION, sessionRevoked("session-1"));
        assertThat(response.status()).isEqualTo(202);
        assertThat(response.isAccepted()).isTrue();
        assertThat(response.body()).isNull();
        assertThat(this.revoked).extracting(SsfSubject::sessionId).containsExactly("session-1");
        assertThat(this.revoked).extracting(SsfSubject::subject).containsExactly("alice");
    }

    @Test
    void acceptsDuplicateWithoutHandlingItAgain() {
        String set = sessionRevoked("session-2");
        assertThat(push(AUTHORIZATION, set).status()).isEqualTo(202);
        assertThat(push(AUTHORIZATION, set).status()).isEqualTo(202);
        assertThat(this.revoked).hasSize(1);
    }

    @Test
    void rejectsTransmitterThatDoesNotAuthenticate() throws Exception {
        for (String authorization : new String[] { null, "Bearer wrong" }) {
            SsfPushResponse response = push(authorization, sessionRevoked("session-3"));
            assertThat(response.status()).isEqualTo(401);
            assertThat(error(response)).containsEntry("err", "authentication_failed");
        }
        assertThat(this.revoked).isEmpty();
    }

    @Test
    void rejectsTransmitterThatDoesNotAuthenticateBeforeTheBodyIsRead() throws Exception {
        for (String authorization : new String[] { null, "Bearer wrong" }) {
            SsfPushResponse response = this.pushHandler.authenticate(authorization);
            assertThat(response.status()).isEqualTo(401);
            assertThat(error(response)).containsEntry("err", "authentication_failed");
        }
        assertThat(this.pushHandler.authenticate(AUTHORIZATION)).isNull();
    }

    @Test
    void leavesTheHeaderThatDependsOnTheIssuerToTheHandlingOfTheSet() {
        SsfSetProcessor processor = new SsfSetProcessor((set) -> {
            throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_REQUEST, "not read");
        }, null, List.of());
        SsfPushHandler perIssuer = new SsfPushHandler(processor, (issuer) -> AUTHORIZATION);
        assertThat(perIssuer.authenticate("Bearer wrong")).isNull();
        assertThat(perIssuer.handle("Bearer wrong", "x".getBytes(StandardCharsets.UTF_8)).status()).isEqualTo(401);
    }

    // ---- an endpoint per transmitter

    @Test
    void endpointOfATransmitterRejectsTheSetOfAnotherTransmitter() throws Exception {
        TestTransmitter other = new TestTransmitter();
        try {
            SsfPushHandler twoTransmitters = pushHandler(transmitter, other);
            // a valid SET of the other transmitter, with the header of the other one
            SsfPushResponse response = twoTransmitters.handle(transmitter.issuer(), "Bearer other",
                    set(other).getBytes());
            assertThat(response.status()).isEqualTo(401);
            // and with the header of the endpoint
            response = twoTransmitters.handle(transmitter.issuer(), AUTHORIZATION, set(other).getBytes());
            assertThat(response.status()).isEqualTo(400);
            assertThat(JSONObjectUtils.parse(response.body())).containsEntry("err", "invalid_issuer");
            assertThat(this.revoked).isEmpty();
            // the endpoint of all transmitters takes it
            assertThat(twoTransmitters.handle("Bearer other", set(other).getBytes()).status()).isEqualTo(202);
        }
        finally {
            other.close();
        }
    }

    @Test
    void endpointOfATransmitterChecksItsHeaderBeforeTheBodyIsRead() {
        TestTransmitter other = new TestTransmitter();
        try {
            SsfPushHandler twoTransmitters = pushHandler(transmitter, other);
            // the endpoint of all transmitters cannot tell without the SET
            assertThat(twoTransmitters.authenticate("Bearer wrong")).isNull();
            assertThat(twoTransmitters.authenticate(transmitter.issuer(), "Bearer wrong").status()).isEqualTo(401);
            assertThat(twoTransmitters.authenticate(transmitter.issuer(), null).status()).isEqualTo(401);
            assertThat(twoTransmitters.authenticate(transmitter.issuer(), "Bearer other").status()).isEqualTo(401);
            assertThat(twoTransmitters.authenticate(transmitter.issuer(), AUTHORIZATION)).isNull();
            assertThat(twoTransmitters.authenticate(other.issuer(), "Bearer other")).isNull();
        }
        finally {
            other.close();
        }
    }

    @Test
    void endpointOfATransmitterRejectsWhatIsNoSet() throws Exception {
        SsfPushResponse response = this.pushHandler.handle(transmitter.issuer(), AUTHORIZATION, "not a jwt".getBytes());
        assertThat(response.status()).isEqualTo(400);
        assertThat(JSONObjectUtils.parse(response.body())).containsEntry("err", "invalid_request");
        assertThat(
                this.pushHandler.handle(transmitter.issuer(), AUTHORIZATION, new byte[SsfPushHandler.MAX_SET_SIZE + 1])
                    .status())
            .isEqualTo(413);
        // forged: the issuer of the endpoint, the key of another transmitter
        TestTransmitter forger = new TestTransmitter();
        try {
            String forged = forger.signSet(forger.setClaims("CaepSessionRevoked", opaque("session-1"))
                .issuer(transmitter.issuer())
                .audience(TestTransmitter.AUDIENCE)
                .build());
            response = this.pushHandler.handle(transmitter.issuer(), AUTHORIZATION, forged.getBytes());
            assertThat(response.status()).isEqualTo(400);
            assertThat(this.revoked).isEmpty();
        }
        finally {
            forger.close();
        }
    }

    @Test
    void endpointOfATransmitterAcceptsAndHandlesItsSet() {
        SsfPushResponse response = this.pushHandler.handle(transmitter.issuer(), AUTHORIZATION,
                set(transmitter).getBytes());
        assertThat(response.status()).isEqualTo(202);
        assertThat(this.revoked).hasSize(1);
    }

    /**
     * A receiver of two transmitters, each with a header of its own:
     * {@link #AUTHORIZATION} and {@code Bearer other}.
     */
    private SsfPushHandler pushHandler(TestTransmitter first, TestTransmitter second) {
        SsfHttpClient httpClient = new JdkSsfHttpClient();
        Map<String, SsfSetVerifier> verifiers = new LinkedHashMap<>();
        for (TestTransmitter each : List.of(first, second)) {
            NimbusSsfSetVerifier verifier = new NimbusSsfSetVerifier(each.issuer(), each::jwksUri, httpClient);
            verifier.setExpectedAudience(TestTransmitter.AUDIENCE);
            verifiers.put(each.issuer(), verifier);
        }
        SsfEventHandler handler = (eventContext) -> {
            if (first.issuer().equals(eventContext.eventToken().iss())) {
                this.revoked.add(eventContext.subjectFor("CaepSessionRevoked"));
            }
        };
        SsfSetProcessor processor = new SsfSetProcessor(new IssuerRoutingSsfSetVerifier(verifiers),
                new InMemorySsfJtiDedupStore(100), List.of(handler));
        return new SsfPushHandler(processor,
                (issuer) -> first.issuer().equals(issuer) ? AUTHORIZATION : "Bearer other");
    }

    private static String set(TestTransmitter transmitter) {
        return transmitter.signSet(transmitter.setClaims("CaepSessionRevoked", opaque("session-1"))
            .audience(TestTransmitter.AUDIENCE)
            .build());
    }

    @Test
    void rejectsSetWithAJtiThatHoldsNul() throws Exception {
        String set = transmitter.signSet(transmitter.setClaims("CaepSessionRevoked", opaque("session-1"))
            .audience(TestTransmitter.AUDIENCE)
            .jwtID("order-\u0000-1")
            .build());
        SsfPushResponse response = push(AUTHORIZATION, set);
        assertThat(response.status()).isEqualTo(400);
        assertThat(error(response)).containsEntry("err", "invalid_request");
    }

    @Test
    void rejectsSetWithTextThatIsNotUnicode() throws Exception {
        // an escaped surrogate without its pair (RFC 8259, section 8.2), as jti and in
        // a claim the receiver does not read
        for (String claim : List.of("jti", "txn")) {
            String claims = transmitter.setClaims("CaepSessionRevoked", opaque("session-1"))
                .audience(TestTransmitter.AUDIENCE)
                .claim(claim, "PLACEHOLDER")
                .build()
                .toString()
                .replace("PLACEHOLDER", "\\uD800");
            SsfPushResponse response = push(AUTHORIZATION, transmitter.signSet(claims));
            assertThat(response.status()).as(claim).isEqualTo(400);
            assertThat(error(response)).as(claim).containsEntry("err", "invalid_request");
        }
    }

    @Test
    void rejectsInvalidSetWithErrorDocument() throws Exception {
        SsfPushResponse malformed = push(AUTHORIZATION, "not-a-set");
        assertThat(malformed.status()).isEqualTo(400);
        assertThat(error(malformed)).containsEntry("err", "invalid_request").containsKey("description");

        SsfPushResponse wrongAudience = push(AUTHORIZATION, transmitter.signSet(
                transmitter.setClaims("CaepSessionRevoked", opaque("x")).audience("https://other.example").build()));
        assertThat(wrongAudience.status()).isEqualTo(400);
        assertThat(error(wrongAudience)).containsEntry("err", "invalid_audience");
    }

    @Test
    void rejectsOversizedSet() {
        byte[] body = new byte[SsfPushHandler.MAX_SET_SIZE + 1];
        assertThat(this.pushHandler.handle(AUTHORIZATION, body).status()).isEqualTo(413);
    }

    @Test
    void asksForRedeliveryWhenHandlerFails() {
        String set = sessionRevoked("session-4");
        this.failures.add(new IllegalStateException("store is down"));
        assertThat(push(AUTHORIZATION, set).status()).isEqualTo(500);
        assertThat(push(AUTHORIZATION, set).status()).isEqualTo(202);
        assertThat(this.revoked).hasSize(1);
    }

    @Test
    void asksForRedeliveryWhileTransmitterKeysAreUnavailable() {
        try (TestTransmitter unavailable = new TestTransmitter(MetadataLocation.NONE)) {
            SsfPushHandler handler = pushHandler(unavailable);
            String set = unavailable.set("CaepSessionRevoked",
                    complex(issSub(unavailable.issuer(), "alice"), opaque("session-5")));
            assertThat(handler.handle(AUTHORIZATION, set.getBytes(StandardCharsets.UTF_8)).status()).isEqualTo(503);
            unavailable.publishMetadata(MetadataLocation.SSF);
            assertThat(handler.handle(AUTHORIZATION, set.getBytes(StandardCharsets.UTF_8)).status()).isEqualTo(202);
        }
    }

    private SsfPushResponse push(String authorization, String set) {
        return this.pushHandler.handle(authorization, set.getBytes(StandardCharsets.UTF_8));
    }

    private static String sessionRevoked(String sessionId) {
        return transmitter.set("CaepSessionRevoked", complex(issSub(transmitter.issuer(), "alice"), opaque(sessionId)));
    }

    private static Map<String, Object> error(SsfPushResponse response) throws Exception {
        return JSONObjectUtils.parse(response.body());
    }

}
