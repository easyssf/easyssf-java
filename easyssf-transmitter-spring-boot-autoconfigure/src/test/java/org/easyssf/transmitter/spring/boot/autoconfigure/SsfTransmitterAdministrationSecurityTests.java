package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.util.List;

import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.spring.boot.actuate.SsfTransmitterOutboxEndpoint;
import org.easyssf.transmitter.spring.boot.security.AuthoritySsfTransmitterAuthorizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Who may operate the transmitter, by authorities of Spring Security.
 */
class SsfTransmitterAdministrationSecurityTests {

    private static final String ISSUER = "https://idp.example";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SsfTransmitterAdministrationSecurityAutoConfiguration.class,
                SsfTransmitterAutoConfiguration.class, SsfTransmitterActuatorAutoConfiguration.class))
        .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                "easyssf.transmitter.receivers.acme.access-token=secret");

    private final ApplicationContextRunner secured = this.runner.withPropertyValues(
            "easyssf.transmitter.administration.manage-authority=ROLE_SSF_ADMIN",
            "easyssf.transmitter.administration.read-authority=ROLE_SSF_VIEWER");

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void callerWith(String... authorities) {
        SecurityContextHolder.getContext()
            .setAuthentication(new TestingAuthenticationToken("operator", "n/a", authorities));
    }

    private static String streamOf(SsfTransmitter transmitter) {
        return transmitter.streamManagementService()
            .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null))
            .streamId();
    }

    @Test
    void callerThatIsNotAuthenticatedIsRefusedAsSpringSecurityRefuses() {
        this.secured.run((context) -> {
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            assertThatExceptionOfType(AuthenticationCredentialsNotFoundException.class)
                .isThrownBy(() -> transmitter.streamAdministrationService().getEventStreams());
            SecurityContextHolder.getContext()
                .setAuthentication(new AnonymousAuthenticationToken("key", "anonymous",
                        AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
            assertThatExceptionOfType(AuthenticationCredentialsNotFoundException.class)
                .isThrownBy(() -> transmitter.outboxAdministration().counts(SsfOutboxKinds.POLL));
        });
    }

    @Test
    void callerWithoutTheAuthorityIsRefused() {
        this.secured.run((context) -> {
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            String streamId = streamOf(transmitter);
            callerWith("ROLE_USER");
            assertThatExceptionOfType(AccessDeniedException.class)
                .isThrownBy(() -> transmitter.streamAdministrationService().getEventStreams())
                .withMessageContaining("stream:read")
                .withMessageContaining("ROLE_SSF_VIEWER or ROLE_SSF_ADMIN");
            // whoever may look may not change
            callerWith("ROLE_SSF_VIEWER");
            assertThat(transmitter.streamAdministrationService().getEventStreams()).hasSize(1);
            assertThatExceptionOfType(AccessDeniedException.class)
                .isThrownBy(() -> transmitter.streamAdministrationService().deleteStream(streamId))
                .withMessageContaining("stream:delete")
                .withMessageContaining("needs the authority ROLE_SSF_ADMIN");
            assertThat(transmitter.streamAdministrationService().findEventStream(streamId)).isPresent();
        });
    }

    @Test
    void actuatorEndpointOfTheOutboxAsksTheSameAuthorizer() {
        this.secured.run((context) -> {
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            streamOf(transmitter);
            transmitter.publish("CaepSessionRevoked", SsfSubject.email("user@example.com"), null);
            String id = SsfTransmitterAuthorizer.asSystem(() -> transmitter.outboxAdministration()
                .entries(SsfOutboxKinds.POLL, SsfOutboxStatus.PENDING, 1)
                .get(0)
                .id());
            SsfTransmitterOutboxEndpoint endpoint = context.getBean(SsfTransmitterOutboxEndpoint.class);
            assertThatExceptionOfType(AuthenticationCredentialsNotFoundException.class).isThrownBy(endpoint::outbox);
            callerWith("ROLE_SSF_VIEWER");
            assertThat(endpoint.outbox()).containsKeys("push", "poll");
            assertThat(endpoint.entry(id)).isNotNull();
            assertThatExceptionOfType(AccessDeniedException.class).isThrownBy(() -> endpoint.delete(id));
            assertThatExceptionOfType(AccessDeniedException.class).isThrownBy(() -> endpoint.retry("no-such-entry"));
            callerWith("ROLE_SSF_ADMIN");
            assertThat(endpoint.delete(id)).isNotNull();
            assertThat(endpoint.entry(id)).isNull();
        });
    }

    @Test
    void callerWithTheAuthorityToManageMayDoEverything() {
        this.secured.run((context) -> {
            assertThat(context).hasSingleBean(AuthoritySsfTransmitterAuthorizer.class);
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            String streamId = streamOf(transmitter);
            callerWith("ROLE_SSF_ADMIN");
            transmitter.streamAdministrationService().updateStatus(streamId, "paused", "maintenance");
            assertThat(transmitter.outboxAdministration().counts(SsfOutboxKinds.POLL)).isNotEmpty();
            transmitter.streamAdministrationService().deleteStream(streamId);
            assertThat(transmitter.streamAdministrationService().getEventStreams()).isEmpty();
        });
    }

    @Test
    void codeOfTheApplicationWithoutAUserRunsAsTheSystem() {
        this.secured.run((context) -> {
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            streamOf(transmitter);
            assertThat(SsfTransmitterAuthorizer
                .asSystem(() -> transmitter.streamAdministrationService().getEventStreams())).hasSize(1);
        });
    }

    @Test
    void nothingIsCheckedWithoutTheProperty() {
        this.runner.run((context) -> {
            assertThat(context).doesNotHaveBean(SsfTransmitterAuthorizer.class);
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            assertThat(transmitter.streamAdministrationService().getEventStreams()).isEmpty();
            assertThat(context.getBean(SsfTransmitterOutboxEndpoint.class).outbox()).containsKeys("push", "poll");
        });
    }

    @Test
    void authorizerOfTheApplicationTakesThePlaceOfTheAuthorities() {
        this.secured.withBean(SsfTransmitterAuthorizer.class, () -> (operation, operated) -> {
            if (!operation.isRead()) {
                throw new AccessDeniedException("read only: " + operated.issuer());
            }
        }).run((context) -> {
            assertThat(context).doesNotHaveBean(AuthoritySsfTransmitterAuthorizer.class);
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            String streamId = streamOf(transmitter);
            assertThat(transmitter.streamAdministrationService().getEventStreams()).hasSize(1);
            assertThatExceptionOfType(AccessDeniedException.class)
                .isThrownBy(() -> transmitter.streamAdministrationService().deleteStream(streamId))
                .withMessage("read only: " + ISSUER);
        });
    }

}
