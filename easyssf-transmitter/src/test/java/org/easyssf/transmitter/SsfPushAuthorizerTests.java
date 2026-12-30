package org.easyssf.transmitter;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpException;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.transmitter.delivery.push.SsfHttpSetPusher;
import org.easyssf.transmitter.delivery.push.SsfPushAuthorizer;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Outcome;
import org.easyssf.transmitter.delivery.push.SsfSetPusher.Result;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What sends a push in the way its receiver takes it for authorized: the header of the
 * stream by default, and whatever an application needs beyond that.
 */
class SsfPushAuthorizerTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final URI ENDPOINT = URI.create("https://receiver.example/push");

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    /**
     * Answers with what a test lines up, 202 if nothing, and notes the requests.
     */
    private static final class Receiver implements SsfHttpClient {

        private final List<SsfHttpRequest> requests = new ArrayList<>();

        private final Deque<SsfHttpResponse> answers = new ArrayDeque<>();

        @Override
        public SsfHttpResponse execute(SsfHttpRequest request) {
            this.requests.add(request);
            SsfHttpResponse answer = this.answers.poll();
            return (answer != null) ? answer : new SsfHttpResponse(202, Map.of(), "");
        }

    }

    private final Receiver receiver = new Receiver();

    private final SsfHttpSetPusher pusher = new SsfHttpSetPusher(this.receiver);

    private static SsfPushAuthorizer.Context stream(String authorizationHeader) {
        return SsfPushAuthorizer.Context.builder(ISSUER, "acme", "stream-1")
            .authorizationHeader(authorizationHeader)
            .build();
    }

    @Test
    void pushThatCannotBeAuthorizedHasFailedAndNothingIsSent() {
        this.pusher.setAuthorizer((request, context, client) -> {
            throw new SsfHttpException("no access token for " + context.receiver());
        });
        Result result = this.pusher.push(ENDPOINT, "set", stream("Bearer s3cret"));
        // worth another try, as a receiver that cannot be reached is
        assertThat(result.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(result.error()).contains("no access token for acme");
        assertThat(this.receiver.requests).isEmpty();

        // an exception that is none of easyssf is kept with the entry by its type: its
        // message is text of somebody else and may name the endpoint with its query
        this.pusher.setAuthorizer((request, context, client) -> {
            throw new IOException("POST " + request.uri() + "?token=s3cr3t failed");
        });
        assertThat(this.pusher.push(ENDPOINT, "set", stream("Bearer s3cret")).error()).isEqualTo("java.io.IOException");
    }

    @Test
    void headerOfTheStreamIsSentByDefault() {
        assertThat(this.pusher.push(ENDPOINT, "set", stream("Bearer s3cret")).outcome()).isEqualTo(Outcome.ACCEPTED);
        assertThat(this.pusher.push(ENDPOINT, "set", stream(null)).outcome()).isEqualTo(Outcome.ACCEPTED);
        assertThat(this.receiver.requests).hasSize(2);
        SsfHttpRequest authorized = this.receiver.requests.get(0);
        assertThat(authorized.headers()).containsEntry("Authorization", "Bearer s3cret");
        assertThat(authorized.body()).isEqualTo("set");
        assertThat(authorized.uri()).isEqualTo(ENDPOINT);
        assertThat(this.receiver.requests.get(1).headers()).doesNotContainKey("Authorization");
    }

    @Test
    void requestIsHandedOverWithoutAnyAuthorization() {
        AtomicReference<SsfHttpRequest> handed = new AtomicReference<>();
        this.pusher.setAuthorizer((request, context, client) -> {
            handed.set(request);
            // a token of the transmitter's own in place of the header of the stream
            return client.execute(request.withBearerToken("token-for-" + context.receiver()));
        });
        this.pusher.push(ENDPOINT, "set", stream("Bearer s3cret"));
        assertThat(handed.get().headers()).doesNotContainKey("Authorization");
        assertThat(this.receiver.requests.get(0).headers()).containsEntry("Authorization", "Bearer token-for-acme");
    }

    @Test
    void authorizerSendsAgainWhenTheReceiverAsksForSomething() {
        // as a receiver does that wants a nonce in the proof (RFC 9449, section 8)
        this.receiver.answers.add(new SsfHttpResponse(401, Map.of("DPoP-Nonce", List.of("nonce-1")), ""));
        this.pusher.setAuthorizer((request, context, client) -> {
            SsfHttpResponse first = client.execute(request.withHeader("DPoP", "proof"));
            List<String> nonce = first.headers().get("DPoP-Nonce");
            if (first.status() != 401 || nonce == null) {
                return first;
            }
            return client.execute(request.withHeader("DPoP", "proof with " + nonce.get(0)));
        });
        // judged by the last answer
        assertThat(this.pusher.push(ENDPOINT, "set", stream(null)).outcome()).isEqualTo(Outcome.ACCEPTED);
        assertThat(this.receiver.requests).extracting((request) -> request.headers().get("DPoP"))
            .containsExactly("proof", "proof with nonce-1");
    }

    @Test
    void authorizerSendsWithAClientOfItsOwn() {
        // one that presents a certificate for this receiver, say
        Receiver withCertificate = new Receiver();
        withCertificate.answers.add(new SsfHttpResponse(400, Map.of(), "{\"err\":\"invalid_key\"}"));
        this.pusher.setAuthorizer((request, context, client) -> withCertificate.execute(request));
        Result result = this.pusher.push(ENDPOINT, "set", stream(null));
        // and the pusher reads its answer as any other (RFC 8935, section 2.3)
        assertThat(result.outcome()).isEqualTo(Outcome.REFUSED);
        assertThat(result.error()).isEqualTo("invalid_key");
        assertThat(withCertificate.requests).hasSize(1);
        assertThat(this.receiver.requests).isEmpty();
    }

    @Test
    void pushThatIsForNoStreamSendsItsHeaderAndDoesNotAsk() {
        this.pusher.setAuthorizer((request, context, client) -> {
            throw new IOException("not asked");
        });
        assertThat(this.pusher.push(ENDPOINT, "Bearer s3cret", "set").outcome()).isEqualTo(Outcome.ACCEPTED);
        assertThat(this.receiver.requests.get(0).headers()).containsEntry("Authorization", "Bearer s3cret");
    }

    @Test
    void authorizerIsToldTheStreamAndWhatIsKnownOfItsReceiver() {
        SsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();
        registrations.save(ISSUER,
                SsfReceiverRegistration.builder("acme").attributes(Map.of("authorization", "dpop")).build());
        List<SsfPushAuthorizer.Context> asked = new ArrayList<>();
        this.pusher.setAuthorizer((request, context, client) -> {
            asked.add(context);
            return SsfPushAuthorizer.header().push(request, context, client);
        });
        try (SsfTransmitter transmitter = SsfTransmitter
            .builder(SsfTransmitterSettings.builder(ISSUER).build(), NimbusSsfSetSigner.generate())
            .receiverRegistrationStore(registrations)
            .pusher(this.pusher)
            .pushExecutor(Runnable::run)
            .build()) {
            SsfStreamConfiguration stream = transmitter.streamManagementService()
                .createStream("acme",
                        SsfStreamRequest.push(ENDPOINT, "Bearer s3cret", List.of("CaepSessionRevoked"), null));
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);

            assertThat(asked).hasSize(1);
            SsfPushAuthorizer.Context context = asked.get(0);
            assertThat(context.issuer()).isEqualTo(ISSUER);
            assertThat(context.receiver()).isEqualTo("acme");
            assertThat(context.streamId()).isEqualTo(stream.streamId());
            assertThat(context.registration().orElseThrow().attributes()).containsEntry("authorization", "dpop");
            assertThat(context.authorizationHeader()).isEqualTo("Bearer s3cret");
            // a secret: not in what is logged of the context
            assertThat(context.toString()).doesNotContain("s3cret");
            assertThat(this.receiver.requests.get(0).headers()).containsEntry("Authorization", "Bearer s3cret");
        }
    }

}
