package org.easyssf.conformance.transmitter;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import javax.net.ssl.SSLContext;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.delivery.push.JdkSsfSetPusher;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.spring.boot.SsfTransmitterCustomizer;
import org.easyssf.transmitter.stream.SsfEventStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Spring Boot transmitter under test: an application with the starter and Spring
 * Security, configured with {@code easyssf.transmitter.*} alone. What it adds is what the
 * suite needs and an application would not have: trust in the certificate of the suite
 * for the pushes, and CAEP events nobody triggers.
 */
@SpringBootApplication
@RestController
public class CtsTransmitterApplication {

    private static final Logger logger = LoggerFactory.getLogger(CtsTransmitterApplication.class);

    private static final SsfSubject USER = SsfSubject
        .from(SsfSubjectIdentifiers.issSub("https://idp.example.com", "user-1234"));

    /**
     * Something of the application next to the transmitter, behind its login.
     */
    @GetMapping("/status")
    String status() {
        return "up";
    }

    /**
     * The pushes go to the suite, whose certificate is its own.
     */
    @Bean
    SsfSetPusher suiteTrustingSetPusher(SSLContext suiteSslContext) {
        return new JdkSsfSetPusher(
                HttpClient.newBuilder().sslContext(suiteSslContext).connectTimeout(Duration.ofSeconds(10)).build());
    }

    /**
     * The module of the CAEP Interoperability Profile asks for a verification and then
     * waits for events: nobody is there to trigger them, so the verification request
     * does.
     */
    @Bean
    SsfTransmitterCustomizer caepEventsOnVerification(ObjectProvider<SsfTransmitter> transmitter) {
        return (builder) -> builder
            .verificationListener((stream) -> publishCaepEvents(transmitter.getObject(), stream));
    }

    private static void publishCaepEvents(SsfTransmitter transmitter, SsfEventStream stream) {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> reason = Map.of("en", "Triggered for the conformance test");
        transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked",
                Map.of("event_timestamp", now, "initiating_entity", "admin", "reason_admin", reason)), USER);
        transmitter
            .publish(
                    SsfCaepEvent.of("CaepCredentialChange", Map.of("event_timestamp", now, "credential_type",
                            "password", "change_type", "update", "initiating_entity", "user", "reason_admin", reason)),
                    USER);
        transmitter.publish(SsfCaepEvent.of("CaepDeviceComplianceChange",
                Map.of("event_timestamp", now, "previous_status", "compliant", "current_status", "not-compliant",
                        "initiating_entity", "policy", "reason_admin", reason)),
                USER);
        transmitter.publish(
                SsfCaepEvent.of("CaepRiskLevelChange",
                        Map.of("event_timestamp", now, "principal", "USER", "previous_level", "LOW", "current_level",
                                "HIGH", "risk_reason", "PASSWORD_FOUND_IN_DATA_BREACH", "initiating_entity", "system")),
                USER);
        logger.info("Published the CAEP events for stream {}", stream.streamId());
    }

}
