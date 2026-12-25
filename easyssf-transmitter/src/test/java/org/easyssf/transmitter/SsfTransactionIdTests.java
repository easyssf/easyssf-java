package org.easyssf.transmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.stream.SsfStreamConfiguration;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.set.SsfSetFactory;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The {@code txn} of the SETs: one for the SETs an event becomes, and the application's
 * to choose.
 */
class SsfTransactionIdTests {

    private static final SsfSubject USER = SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com"));

    private final SsfSetFactory setFactory = new SsfSetFactory();

    private final SsfTransmitter transmitter = SsfTransmitter
        .builder(SsfTransmitterSettings.builder("https://transmitter.example").build(), NimbusSsfSetSigner.generate())
        .setFactory(this.setFactory)
        .build();

    @AfterEach
    void close() {
        this.transmitter.close();
    }

    private SsfStreamConfiguration createStream(String receiver) {
        return this.transmitter.streamManagementService()
            .createStream(receiver, SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
    }

    @SuppressWarnings("unchecked")
    private List<String> transactionIds(String receiver, SsfStreamConfiguration stream) throws Exception {
        Map<String, String> sets = (Map<String, String>) this.transmitter.pollService()
            .poll(receiver, stream.streamId(), Map.of())
            .get("sets");
        this.transmitter.pollService().poll(receiver, stream.streamId(), Map.of("ack", List.copyOf(sets.keySet())));
        List<String> transactionIds = new java.util.ArrayList<>();
        for (String set : sets.values()) {
            transactionIds.add((String) SignedJWT.parse(set).getJWTClaimsSet().getClaim("txn"));
        }
        return transactionIds;
    }

    @Test
    void setsOfOneEventShareATransactionAndThoseOfAnotherDoNot() throws Exception {
        SsfStreamConfiguration first = createStream("first");
        SsfStreamConfiguration second = createStream("second");
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);

        List<String> ofFirst = transactionIds("first", first);
        List<String> ofSecond = transactionIds("second", second);
        assertThat(ofFirst).hasSize(2).doesNotContainNull().doesNotHaveDuplicates();
        assertThat(ofSecond).isEqualTo(ofFirst);
    }

    @Test
    void applicationChoosesTheTransactionId() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        this.setFactory.setTransactionIdGenerator(() -> "request-" + requests.incrementAndGet());
        SsfStreamConfiguration first = createStream("first");
        SsfStreamConfiguration second = createStream("second");

        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        this.transmitter.streamManagementService().requestVerification("first", first.streamId(), "state");
        assertThat(transactionIds("first", first)).containsExactly("request-1", "request-2");
        assertThat(transactionIds("second", second)).containsExactly("request-1");
        // asked once per event, not once per stream
        assertThat(requests).hasValue(2);
    }

    @Test
    void noTransactionIdIsSentWhenTheApplicationHasNone() throws Exception {
        this.setFactory.setTransactionIdGenerator(() -> null);
        SsfStreamConfiguration stream = createStream("receiver");
        this.transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
        assertThat(transactionIds("receiver", stream)).containsExactly((String) null);
    }

    @Test
    void factoryCanBeExtendedInstead() throws Exception {
        SsfTransmitter extended = SsfTransmitter
            .builder(SsfTransmitterSettings.builder("https://other.example").build(), NimbusSsfSetSigner.generate())
            .setFactory(new SsfSetFactory() {
                @Override
                public String newTransactionId() {
                    return "trace-42";
                }
            })
            .build();
        try (extended) {
            SsfStreamConfiguration stream = extended.streamManagementService()
                .createStream("receiver", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
            extended.publish(SsfCaepEvent.of("CaepSessionRevoked", null), USER);
            Map<?, ?> sets = (Map<?, ?>) extended.pollService()
                .poll("receiver", stream.streamId(), Map.of())
                .get("sets");
            assertThat(SignedJWT.parse((String) sets.values().iterator().next()).getJWTClaimsSet().getClaim("txn"))
                .isEqualTo("trace-42");
        }
    }

}
