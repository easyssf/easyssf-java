package org.easyssf.transmitter;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.set.SsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * An event that is published more than once under an idempotency key is one SET for a
 * stream.
 */
class SsfIdempotentPublishTests {

    private static final String ISSUER = "https://transmitter.example";

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.issSub(ISSUER, "user-1"));

    private static final SsfCaepEvent REVOKED = SsfCaepEvent.of("CaepSessionRevoked", null);

    private final RecordingSetPusher pusher = new RecordingSetPusher();

    private final AtomicInteger signed = new AtomicInteger();

    /**
     * Signs, and counts how often it was asked to.
     */
    private final SsfSetSigner signer = new SsfSetSigner() {

        private final SsfSetSigner signer = NimbusSsfSetSigner.generate();

        @Override
        public String sign(Map<String, Object> claims) {
            SsfIdempotentPublishTests.this.signed.incrementAndGet();
            return this.signer.sign(claims);
        }

        @Override
        public Map<String, Object> jwkSet() {
            return this.signer.jwkSet();
        }

    };

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder(ISSUER).build(), this.signer)
        .pusher(this.pusher)
        .pushExecutor(Runnable::run)
        .build();

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    private SsfStreamConfiguration pushStream(String receiver) {
        return this.transmitter.streamManagementService()
            .createStream(receiver, SsfStreamRequest.push(URI.create("https://" + receiver + ".example/push"), null,
                    List.of("CaepSessionRevoked", "CaepCredentialChange"), null));
    }

    @Test
    void keyHasToNameSomething() {
        assertThatIllegalArgumentException().isThrownBy(() -> this.transmitter.publish(REVOKED, USER, " "));
        assertThatIllegalArgumentException().isThrownBy(() -> this.transmitter.publish(REVOKED, USER, null));
    }

    @Test
    void eventPublishedTwiceUnderItsKeyIsPushedOnce() {
        pushStream("acme");
        List<String> first = this.transmitter.publish(REVOKED, USER, "logout-4711");
        List<String> second = this.transmitter.publish(REVOKED, USER, "logout-4711");
        assertThat(first).hasSize(1);
        // the same SET, also after it was delivered
        assertThat(second).isEqualTo(first);
        assertThat(this.pusher.pushes).hasSize(1);
    }

    @Test
    void eventPublishedAgainUnderItsKeyIsNotSignedAgain() {
        pushStream("acme");
        this.transmitter.streamManagementService()
            .createStream("globex", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        List<String> first = this.transmitter.publish(REVOKED, USER, "logout-4711");
        assertThat(this.signed).hasValue(2);
        // the streams have their SETs, pushed and delivered or waiting to be fetched
        assertThat(this.transmitter.publish(REVOKED, USER, "logout-4711")).isEqualTo(first);
        assertThat(this.signed).hasValue(2);

        // a stream that came later has none yet and gets one
        pushStream("initech");
        assertThat(this.transmitter.publish(REVOKED, USER, "logout-4711")).hasSize(3).containsAll(first);
        assertThat(this.signed).hasValue(3);
        assertThat(this.pusher.pushes).hasSize(2);
    }

    @Test
    void eventPublishedTwiceUnderItsKeyIsPolledOnce() {
        SsfStreamConfiguration stream = this.transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
        this.transmitter.publish(REVOKED, USER, "logout-4711");
        this.transmitter.publish(REVOKED, USER, "logout-4711");
        assertThat((Map<?, ?>) this.transmitter.pollService().poll("acme", stream.streamId(), Map.of()).get("sets"))
            .hasSize(1);
    }

    @Test
    void everyStreamGetsASetOfItsOwnForOneKey() {
        pushStream("acme");
        pushStream("globex");
        List<String> jtis = this.transmitter.publish(REVOKED, USER, "logout-4711");
        // a jti is unique for its issuer (RFC 7519, section 4.1.7)
        assertThat(jtis).hasSize(2).doesNotHaveDuplicates();
        assertThat(this.transmitter.publish(REVOKED, USER, "logout-4711")).containsExactlyElementsOf(jtis);
        assertThat(this.pusher.pushes).hasSize(2);
    }

    @Test
    void anotherKeyOrAnotherEventTypeIsAnotherEvent() {
        pushStream("acme");
        String first = this.transmitter.publish(REVOKED, USER, "logout-4711").get(0);
        assertThat(this.transmitter.publish(REVOKED, USER, "logout-4712")).doesNotContain(first);
        // one SET of a transmitter upstream may carry two events
        assertThat(this.transmitter.publish(SsfCaepEvent.of("CaepCredentialChange", null), USER, "logout-4711"))
            .hasSize(1)
            .doesNotContain(first);
        assertThat(this.pusher.pushes).hasSize(3);
    }

    @Test
    void eventWithoutAKeyIsANewSetEveryTime() {
        pushStream("acme");
        this.transmitter.publish(REVOKED, USER);
        this.transmitter.publish(REVOKED, USER);
        assertThat(this.pusher.pushes).hasSize(2);
    }

    @Test
    void jtiOfAKeyIsAHashThatTellsNothingOfTheKey() {
        pushStream("acme");
        String jti = this.transmitter.publish(REVOKED, USER, "logout-4711").get(0);
        // SHA-256 in hexadecimal
        assertThat(jti).matches("[0-9a-f]{64}").doesNotContain("4711");
    }

}
