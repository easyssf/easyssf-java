package org.easyssf.receiver.spring.boot.autoconfigure;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.event.SsfEvent;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.receiver.event.SsfEventAction;
import org.easyssf.receiver.event.SsfEventActionHandler;
import org.easyssf.receiver.event.SsfEventContext;
import org.easyssf.receiver.jdbc.JdbcSsfJtiDedupStore;
import org.easyssf.receiver.jdbc.JdbcSsfPollAckStore;
import org.easyssf.receiver.jdbc.JdbcSsfStoreCleanup;
import org.easyssf.receiver.jdbc.JdbcSsfTokenRevocationStore;
import org.easyssf.receiver.metrics.MicrometerSsfReceiverMetrics;
import org.easyssf.receiver.metrics.SsfReceiverMetrics;
import org.easyssf.receiver.poll.SsfPollAckStore;
import org.easyssf.receiver.poll.SsfPoller;
import org.easyssf.receiver.revocation.InMemorySsfTokenRevocationStore;
import org.easyssf.receiver.revocation.SsfTokenRevocationEventHandler;
import org.easyssf.receiver.revocation.SsfTokenRevocationStore;
import org.easyssf.receiver.session.SsfSessionTerminationEventHandler;
import org.easyssf.receiver.session.SsfSessionTerminator;
import org.easyssf.receiver.set.InMemorySsfJtiDedupStore;
import org.easyssf.receiver.set.NimbusSsfSetVerifier;
import org.easyssf.receiver.set.SsfJtiDedupStore;
import org.easyssf.receiver.set.SsfSetPolicy;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.set.SsfSetVerificationException;
import org.easyssf.receiver.set.SsfSetVerifier;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties;
import org.easyssf.receiver.spring.boot.SsfTransmitterCustomizer;
import org.easyssf.receiver.spring.boot.SsfTransmitterFactory;
import org.easyssf.receiver.spring.boot.SsfTransmitterProperties;
import org.easyssf.receiver.spring.boot.http.RestClientSsfHttpClient;
import org.easyssf.receiver.spring.boot.oidcclient.DefaultSsfPrincipalNameResolver;
import org.easyssf.receiver.spring.boot.oidcclient.HttpSessionSsfSessionTerminator;
import org.easyssf.receiver.spring.boot.oidcclient.SpringSessionSsfSessionTerminator;
import org.easyssf.receiver.spring.boot.oidcclient.SsfPrincipalNameResolver;
import org.easyssf.receiver.spring.boot.oidcclient.SsfRequiredAuthenticationListener;
import org.easyssf.receiver.spring.boot.resourceserver.SsfRevokedTokenValidator;
import org.easyssf.receiver.spring.boot.web.SsfPushEndpoint;
import org.easyssf.receiver.stream.SsfReceiverStream;
import org.easyssf.receiver.stream.SsfStreamClient;
import org.easyssf.receiver.stream.SsfStreamRegistrar;
import org.easyssf.receiver.transmitter.SsfClientAssertionProvider;
import org.easyssf.receiver.transmitter.SsfTransmitter;
import org.easyssf.receiver.transmitter.SsfTransmitterTokenProvider;
import org.easyssf.receiver.transmitter.SsfTransmitters;
import org.easyssf.test.TestTlsIdentity;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.imperative.ImperativeHttpClientAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundleKey;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.ssl.SslManagerBundle;
import org.springframework.boot.ssl.SslOptions;
import org.springframework.boot.ssl.SslStoreBundle;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.MapSessionRepository;
import org.springframework.session.SessionRepository;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;

@ExtendWith(OutputCaptureExtension.class)
class SsfReceiverAutoConfigurationTests {

    private static final AutoConfigurations SSF_RECEIVER = AutoConfigurations.of(SsfReceiverAutoConfiguration.class,
            SsfReceiverMetricsAutoConfiguration.class, SsfReceiverJdbcAutoConfiguration.class,
            SsfReceiverRestClientAutoConfiguration.class, SsfReceiverPushAutoConfiguration.class,
            SsfReceiverPushSecurityAutoConfiguration.class, SsfReceiverResourceServerAutoConfiguration.class,
            SsfReceiverOidcClientAutoConfiguration.class);

    private static final AutoConfigurations REST_CLIENT = AutoConfigurations.of(HttpClientAutoConfiguration.class,
            ImperativeHttpClientAutoConfiguration.class, RestClientAutoConfiguration.class);

    private static final AutoConfigurations JDBC = AutoConfigurations.of(DataSourceAutoConfiguration.class,
            JdbcTemplateAutoConfiguration.class);

    private final WebApplicationContextRunner webContextRunner = new WebApplicationContextRunner()
        .withConfiguration(SSF_RECEIVER)
        .withConfiguration(
                AutoConfigurations.of(DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
                        SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class))
        .withPropertyValues("easyssf.receiver.transmitter-issuer=https://idp.example/realms/test",
                "easyssf.receiver.expected-audience=https://receiver.example");

    /**
     * Without the default transmitter.
     */
    private final WebApplicationContextRunner namedOnlyContextRunner = new WebApplicationContextRunner()
        .withConfiguration(SSF_RECEIVER)
        .withConfiguration(
                AutoConfigurations.of(DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
                        SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class));

    @Test
    void emptyPollResponsesFailThePollUnlessAllowed() {
        for (boolean allowed : List.of(false, true)) {
            this.webContextRunner.withUserConfiguration(EmptyPollResponseConfiguration.class)
                .withPropertyValues("easyssf.receiver.delivery-method=poll",
                        "easyssf.receiver.poll.endpoint-url=https://idp.example/realms/test/poll",
                        "easyssf.receiver.poll.auto-startup=false", "easyssf.receiver.transmitter-access-token=token",
                        "easyssf.receiver.poll.allow-empty-response=" + allowed)
                .run((context) -> {
                    assertThat(context).hasNotFailed();
                    SsfPoller poller = context.getBean(SsfPoller.class);
                    if (allowed) {
                        assertThat(poller.pollNow()).isZero();
                    }
                    else {
                        assertThatIllegalStateException().isThrownBy(poller::pollNow).withMessageContaining("RFC 8936");
                    }
                });
        }
    }

    @Test
    void longPollingIsConfiguredOnThePoller() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.delivery-method=poll",
                    "easyssf.receiver.poll.endpoint-url=https://idp.example/realms/test/poll",
                    "easyssf.receiver.poll.long-polling=true", "easyssf.receiver.poll.long-polling-hold=20s")
            .run((context) -> {
                assertThat(context).hasNotFailed().hasSingleBean(SsfPoller.class);
                assertThat(context.getBean(SsfPoller.class).isLongPolling()).isTrue();
            });
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.delivery-method=poll",
                    "easyssf.receiver.poll.endpoint-url=https://idp.example/realms/test/poll")
            .run((context) -> assertThat(context.getBean(SsfPoller.class).isLongPolling()).isFalse());
    }

    @Test
    void longPollingGetsAJdkClientUnlessTheApplicationClientIsOne() {
        SsfTransmitterProperties properties = new SsfTransmitterProperties();
        properties.setTransmitterIssuer("https://idp.example/realms/test");
        properties.setDeliveryMethod(SsfDeliveryMethod.POLL);
        SsfHttpClient restClient = (request) -> null;
        JdkSsfHttpClient jdkClient = new JdkSsfHttpClient();
        SsfReceiverProperties.Http http = new SsfReceiverProperties.Http();
        http.setUserAgent("my-receiver/1.0");

        // short polling: the client of the application, whatever it is
        assertThat(SsfTransmitterFactory.pollHttpClient("default", properties, restClient, http)).isSameAs(restClient);
        properties.getPoll().setLongPolling(true);
        assertThat(SsfTransmitterFactory.pollHttpClient("default", properties, jdkClient, http)).isSameAs(jdkClient);
        SsfHttpClient pollClient = SsfTransmitterFactory.pollHttpClient("default", properties, restClient, http);
        assertThat(pollClient).isInstanceOf(JdkSsfHttpClient.class).isNotSameAs(restClient);
        assertThat(((JdkSsfHttpClient) pollClient).getUserAgent()).isEqualTo("my-receiver/1.0");
        properties.setDeliveryMethod(SsfDeliveryMethod.PUSH);
        assertThat(SsfTransmitterFactory.pollHttpClient("default", properties, restClient, http)).isSameAs(restClient);
    }

    @Test
    void namedTransmittersWorkWithoutTheDefaultOne() {
        this.namedOnlyContextRunner
            .withPropertyValues("easyssf.receiver.transmitters.a.transmitter-issuer=https://a.example/realms/test",
                    "easyssf.receiver.transmitters.a.expected-audience=https://receiver.example",
                    "easyssf.receiver.transmitters.b.transmitter-issuer=https://b.example/realms/test",
                    "easyssf.receiver.transmitters.b.expected-audience=https://receiver.example",
                    "easyssf.receiver.transmitters.b.delivery-method=poll",
                    "easyssf.receiver.transmitters.b.poll.endpoint-url=https://b.example/realms/test/poll")
            .run((context) -> {
                assertThat(context).hasNotFailed()
                    .hasSingleBean(SsfTransmitters.class)
                    .hasSingleBean(SsfSetProcessor.class);
                SsfTransmitters transmitters = context.getBean(SsfTransmitters.class);
                assertThat(transmitters.all()).extracting(SsfTransmitter::getName).containsExactly("a", "b");
                assertThat(transmitters.primary()).isEmpty();
                assertThat(transmitters.get("b")).get().extracting(SsfTransmitter::getPoller).isNotNull();
                // the beans belong to the default transmitter, which is not configured
                assertThat(context).doesNotHaveBean(SsfStreamClient.class)
                    .doesNotHaveBean(SsfReceiverStream.class)
                    .doesNotHaveBean(SsfPoller.class)
                    .hasSingleBean(SsfPushEndpoint.class);
            });
    }

    @Test
    void transmitterCustomizersApplyToEveryTransmitter() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.transmitter-issuer=https://idp.example/realms/test",
                    "easyssf.receiver.transmitters.b.transmitter-issuer=https://b.example/realms/test",
                    "easyssf.receiver.transmitters.b.expected-audience=https://receiver.example")
            .withBean(SsfTransmitterCustomizer.class,
                    () -> (builder) -> builder.pushAuthorizationHeader("Bearer " + builder.name()))
            .run((context) -> {
                SsfTransmitters transmitters = context.getBean(SsfTransmitters.class);
                assertThat(transmitters.pushAuthorizationHeader("https://idp.example/realms/test"))
                    .isEqualTo("Bearer default");
                assertThat(transmitters.pushAuthorizationHeader("https://b.example/realms/test")).isEqualTo("Bearer b");
            });
    }

    @Test
    void transmitterIsResponsibleForItsOwnIssuerAndTheConfiguredSubjectIssuers() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.transmitter-issuer=https://idp.example/realms/test",
                    "easyssf.receiver.subject-issuers=https://tokens.example",
                    "easyssf.receiver.transmitters.b.transmitter-issuer=https://b.example/realms/test",
                    "easyssf.receiver.transmitters.b.expected-audience=https://receiver.example")
            .run((context) -> {
                SsfTransmitters transmitters = context.getBean(SsfTransmitters.class);
                assertThat(transmitters.subjectIssuers("https://idp.example/realms/test"))
                    .containsExactly("https://idp.example/realms/test", "https://tokens.example");
                // nothing is inherited from the default transmitter
                assertThat(transmitters.subjectIssuers("https://b.example/realms/test"))
                    .containsExactly("https://b.example/realms/test");
            });
    }

    @Test
    void rejectsNamedTransmitterCalledDefaultNextToTheDefaultOne() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.transmitter-issuer=https://idp.example/realms/test",
                    "easyssf.receiver.transmitters.default.transmitter-issuer=https://other.example")
            .run((context) -> assertThat(context).hasFailed()
                .getFailure()
                .rootCause()
                .hasMessageContaining("easyssf.receiver.transmitters"));
    }

    @Test
    void rejectsTwoTransmittersWithTheSameIssuer() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.transmitter-issuer=https://idp.example/realms/test",
                    "easyssf.receiver.transmitters.twin.transmitter-issuer=https://idp.example/realms/test",
                    "easyssf.receiver.transmitters.twin.expected-audience=https://receiver.example")
            .run((context) -> assertThat(context).hasFailed()
                .getFailure()
                .rootCause()
                .hasMessageContaining("same issuer"));
    }

    @Test
    void registersConfiguredEventTypeAliases() {
        this.webContextRunner
            .withPropertyValues("easyssf.event-aliases.AcmeLogin=https://events.acme.example/login",
                    "easyssf.receiver.stream.events-requested=AcmeLogin")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(SsfEventTypes.resolve("AcmeLogin")).isEqualTo("https://events.acme.example/login");
            });
    }

    @Test
    void registersEventTypeAliasesOfTheDeprecatedPropertyOfTheReceiver() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.event-aliases.AcmeLogout=https://events.acme.example/logout",
                    "easyssf.receiver.stream.events-requested=AcmeLogout")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(SsfEventTypes.resolve("AcmeLogout")).isEqualTo("https://events.acme.example/logout");
            });
    }

    @Test
    void takesAnEventTypeAliasThatIsAtBothPropertiesWithTheSameUri() {
        this.webContextRunner
            .withPropertyValues("easyssf.event-aliases.AcmeMoved=https://events.acme.example/moved",
                    "easyssf.receiver.event-aliases.AcmeMoved=https://events.acme.example/moved")
            .run((context) -> assertThat(context).hasNotFailed());
    }

    @Test
    void rejectsEventTypeAliasThatRedefinesABuiltInOne() {
        this.webContextRunner
            .withPropertyValues("easyssf.event-aliases.CaepSessionRevoked=https://events.acme.example/x")
            .run((context) -> assertThat(context).hasFailed()
                .getFailure()
                .rootCause()
                .hasMessageContaining("easyssf.event-aliases.CaepSessionRevoked"));
    }

    @Test
    void rejectsEventTypeAliasOfTheDeprecatedPropertyThatRedefinesABuiltInOne() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.event-aliases.CaepSessionRevoked=https://events.acme.example/x")
            .run((context) -> assertThat(context).hasFailed()
                .getFailure()
                .rootCause()
                .hasMessageContaining("easyssf.receiver.event-aliases.CaepSessionRevoked"));
    }

    @Test
    void configuresReceiverWithPushEndpointAndBothIntegrations() {
        this.webContextRunner.run((context) -> {
            assertThat(context).hasSingleBean(SsfSetVerifier.class);
            assertThat(context).hasSingleBean(SsfJtiDedupStore.class);
            assertThat(context).hasSingleBean(SsfSetProcessor.class);
            assertThat(context).hasSingleBean(SsfPushEndpoint.class);
            assertThat(context).hasBean("ssfPushRouterFunction");
            assertThat(context).hasSingleBean(SsfRevokedTokenValidator.class);
            assertThat(context).hasSingleBean(SsfTokenRevocationEventHandler.class);
            assertThat(context).hasSingleBean(SsfSessionTerminator.class);
            assertThat(context).hasSingleBean(SsfSessionTerminationEventHandler.class);
            assertThat(context).hasSingleBean(SsfRequiredAuthenticationListener.class);
        });
    }

    @Test
    void eventMappedToAnActionNobodyHasIsRefused() {
        this.webContextRunner.withPropertyValues("easyssf.receiver.event-actions.CaepCredentialChange=lock-account")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.event-actions.CaepCredentialChange")
                    .hasMessageContaining("lock-account")
                    .hasMessageContaining("logout-user");
            });
    }

    @Test
    void applicationAddsActionsOfItsOwnAndReplacesThoseOfTheStarter() {
        this.webContextRunner.withUserConfiguration(EventActionsConfiguration.class)
            .withPropertyValues("easyssf.receiver.event-actions.CaepCredentialChange=lock-account",
                    "easyssf.receiver.event-actions.CaepSessionRevoked=logout-user")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                List<String> applied = context.getBean("appliedActions", List.class);
                SsfEventContext set = new SsfEventContext(new SsfEventToken("jti-1", "https://idp.example/realms/test",
                        Instant.now(), List.of(),
                        Map.of(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, Map.of(), SsfEventTypes.CAEP_SESSION_REVOKED,
                                Map.of(), SsfEventTypes.CAEP_TOKEN_CLAIMS_CHANGE, Map.of()),
                        SsfSubjectIdentifiers.issSub("https://idp.example/realms/test", "alice"), null, Map.of()));
                context.getBean(SsfEventActionHandler.class).handle(set);
                // each event by the action of its type; the third has none
                assertThat(applied).containsExactlyInAnyOrder("lock-account CaepCredentialChange",
                        "logout-user CaepSessionRevoked");
                // the starter leaves an event alone whose action the application replaced
                context.getBean(SsfSessionTerminationEventHandler.class).handle(set);
                assertThat(context.getBean("terminatedSubjects", List.class)).isEmpty();
            });
    }

    /**
     * An action of the application is applied in an application that logs no users in as
     * well: what an event does is said for the receiver, not for its OIDC client.
     */
    @Test
    void actionOfTheApplicationIsAppliedWithoutTheOidcClient() {
        this.webContextRunner.withUserConfiguration(EventActionsConfiguration.class)
            .withPropertyValues("easyssf.receiver.oidc-client.enabled=false",
                    "easyssf.receiver.event-actions.CaepCredentialChange=lock-account")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(SsfSessionTerminationEventHandler.class);
                SsfEventContext set = new SsfEventContext(new SsfEventToken("jti-1", "https://idp.example/realms/test",
                        Instant.now(), List.of(),
                        Map.of(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, Map.of(), SsfEventTypes.CAEP_SESSION_REVOKED,
                                Map.of()),
                        SsfSubjectIdentifiers.issSub("https://idp.example/realms/test", "alice"), null, Map.of()));
                context.getBean(SsfEventActionHandler.class).handle(set);
                // the action of the starter for the other event is one for sessions,
                // of which there are none here
                assertThat(context.getBean("appliedActions", List.class))
                    .containsExactly("lock-account CaepCredentialChange");
            });
    }

    /**
     * 'log' needs no sessions: it logs the event in an application that logs no users in
     * as well, a resource server for instance.
     */
    @Test
    void eventIsLoggedWithoutTheOidcClient(CapturedOutput output) {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.oidc-client.enabled=false",
                    "easyssf.receiver.event-actions.CaepCredentialChange=log")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(SsfSessionTerminationEventHandler.class);
                SsfEventContext set = new SsfEventContext(new SsfEventToken("jti-logged",
                        "https://idp.example/realms/test", Instant.now(), List.of(),
                        Map.of(SsfEventTypes.CAEP_CREDENTIAL_CHANGE, Map.of()),
                        SsfSubjectIdentifiers.issSub("https://idp.example/realms/test", "alice"), null, Map.of()));
                context.getBean(SsfEventActionHandler.class).handle(set);
                assertThat(output).contains("CaepCredentialChange event of SET jti-logged about user alice: logged");
                // nothing to warn of: the action applies here
                assertThat(output).doesNotContain("so the action is not applied");
            });
    }

    /**
     * An action for sessions the configuration maps an event to does nothing where there
     * are no sessions, which is said at the start: for what the configuration names, not
     * for the two defaults every application has.
     */
    @Test
    void sessionActionOfTheConfigurationThatCannotApplyIsWarnedOf(CapturedOutput output) {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.oidc-client.enabled=false",
                    "easyssf.receiver.event-actions.RiscAccountDisabled=logout-user")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(output).contains("maps RiscAccountDisabled to 'logout-user'")
                    .contains("so the action is not applied")
                    .doesNotContain("maps CaepSessionRevoked")
                    .doesNotContain("maps CaepCredentialChange");
            });
    }

    /**
     * A JwtDecoder of the application has the validators the application gave it. One
     * that was not given the validator of the receiver accepts revoked tokens, which the
     * start says.
     */
    @Test
    void decoderOfTheApplicationWithoutTheRevokedTokenValidatorIsWarnedAbout(CapturedOutput output) {
        this.webContextRunner.withUserConfiguration(OwnJwtDecoderConfiguration.class).run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(output).contains("The JwtDecoder bean 'ownJwtDecoder' is declared by the application")
                .contains("SsfRevokedTokenValidator");
        });
    }

    @Test
    void decoderOfTheApplicationThatWasGivenTheValidatorIsNotWarnedAbout(CapturedOutput output) {
        this.webContextRunner.withUserConfiguration(ValidatingJwtDecoderConfiguration.class).run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(output).doesNotContain("is declared by the application");
        });
        // the decoder of Spring Boot has every validator bean
        this.webContextRunner.withConfiguration(AutoConfigurations.of(OAuth2ResourceServerAutoConfiguration.class))
            .withPropertyValues("spring.security.oauth2.resourceserver.jwt.jwk-set-uri=https://idp.example/jwks")
            .run((context) -> {
                assertThat(context).hasNotFailed().hasSingleBean(JwtDecoder.class);
                assertThat(output).doesNotContain("is declared by the application");
            });
        // nor is anything said to an application without a decoder, or one that revokes
        // no tokens
        this.webContextRunner.run((context) -> assertThat(output).doesNotContain("is declared by the application"));
        this.webContextRunner.withUserConfiguration(OwnJwtDecoderConfiguration.class)
            .withPropertyValues("easyssf.receiver.resource-server.enabled=false")
            .run((context) -> assertThat(output).doesNotContain("is declared by the application"));
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnJwtDecoderConfiguration {

        @Bean
        JwtDecoder ownJwtDecoder() {
            return (token) -> {
                throw new JwtException("not used");
            };
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class ValidatingJwtDecoderConfiguration {

        @Bean
        JwtDecoder validatingJwtDecoder(SsfRevokedTokenValidator revoked) {
            return (token) -> {
                throw new JwtException("not used");
            };
        }

    }

    /**
     * The action says what the mapping does and nothing of the other handlers: a resource
     * server revokes the tokens of the user on a session revoked event that is mapped to
     * 'log' as well.
     */
    @Test
    void loggingAnEventDoesNotDisableResourceServerRevocation(CapturedOutput output) {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.oidc-client.enabled=false",
                    "easyssf.receiver.event-actions.CaepSessionRevoked=log")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                String issuer = "https://idp.example/realms/test";
                SsfEventContext set = new SsfEventContext(new SsfEventToken("jti-revoked", issuer, Instant.now(),
                        List.of(), Map.of(SsfEventTypes.CAEP_SESSION_REVOKED, Map.of()),
                        SsfSubjectIdentifiers.issSub(issuer, "alice"), null, Map.of()));
                context.getBean(SsfEventActionHandler.class).handle(set);
                context.getBean(SsfTokenRevocationEventHandler.class).handle(set);
                assertThat(context.getBean(SsfTokenRevocationStore.class).getSubjectRevokedAt(issuer, "alice"))
                    .isNotNull();
                assertThat(output).contains("CaepSessionRevoked event of SET jti-revoked about user alice: logged")
                    .doesNotContain("nothing else was done");
            });
    }

    /**
     * An application may have more than one handler for sessions: whether there is one is
     * asked, not which.
     */
    @Test
    void severalSessionHandlersOfTheApplicationDoNotKeepItFromStarting(CapturedOutput output) {
        SsfSessionTerminator terminator = (subject) -> 0;
        this.webContextRunner
            .withBean("firstSessions", SsfSessionTerminationEventHandler.class,
                    () -> SsfSessionTerminationEventHandler.builder(terminator).build())
            .withBean("secondSessions", SsfSessionTerminationEventHandler.class,
                    () -> SsfSessionTerminationEventHandler.builder(terminator).build())
            .withPropertyValues("easyssf.receiver.oidc-client.enabled=false",
                    "easyssf.receiver.event-actions.RiscAccountDisabled=logout-user")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(output).doesNotContain("so the action is not applied");
            });
    }

    @Test
    void defaultsOfTheSessionActionsAreNotWarnedOfWithoutTheOidcClient(CapturedOutput output) {
        this.webContextRunner.withPropertyValues("easyssf.receiver.oidc-client.enabled=false").run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(output).doesNotContain("so the action is not applied");
        });
    }

    @Test
    void pushFilterChainDoesNotReplaceDefaultSecurity() {
        this.webContextRunner.run((context) -> {
            assertThat(context).hasBean("ssfPushSecurityFilterChain");
            assertThat(context).hasBean("defaultSecurityFilterChain");
            assertThat(filterChainNames(context)).first().isEqualTo("ssfPushSecurityFilterChain");
        });
    }

    @Test
    void pushFilterChainPrecedesFilterChainOfApplication() {
        this.webContextRunner.withUserConfiguration(ApplicationSecurityConfiguration.class).run((context) -> {
            assertThat(context).doesNotHaveBean("defaultSecurityFilterChain");
            assertThat(filterChainNames(context)).containsExactly("ssfPushSecurityFilterChain",
                    "applicationSecurityFilterChain");
        });
    }

    @Test
    void pushFilterChainCanBeSwitchedOff() {
        this.webContextRunner.withPropertyValues("easyssf.receiver.push.security.enabled=false").run((context) -> {
            assertThat(context).hasSingleBean(SsfPushEndpoint.class);
            assertThat(context).doesNotHaveBean("ssfPushSecurityFilterChain");
        });
    }

    @Test
    void pushEndpointCanBeSwitchedOff() {
        this.webContextRunner.withPropertyValues("easyssf.receiver.push.enabled=false").run((context) -> {
            assertThat(context).hasSingleBean(SsfSetProcessor.class);
            assertThat(context).doesNotHaveBean(SsfPushEndpoint.class);
            assertThat(context).doesNotHaveBean("ssfPushRouterFunction");
            assertThat(context).doesNotHaveBean("ssfPushSecurityFilterChain");
        });
    }

    @Test
    void integrationsCanBeSwitchedOff() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.resource-server.enabled=false",
                    "easyssf.receiver.oidc-client.enabled=false", "easyssf.receiver.dedup.enabled=false")
            .run((context) -> {
                assertThat(context).hasSingleBean(SsfPushEndpoint.class);
                assertThat(context).doesNotHaveBean(SsfRevokedTokenValidator.class);
                assertThat(context).doesNotHaveBean(SsfSessionTerminator.class);
                assertThat(context).doesNotHaveBean(SsfJtiDedupStore.class);
            });
    }

    @Test
    void receiverCanBeSwitchedOff() {
        new WebApplicationContextRunner().withConfiguration(SSF_RECEIVER)
            .withPropertyValues("easyssf.receiver.enabled=false")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(SsfSetProcessor.class);
                assertThat(context).doesNotHaveBean(SsfPushEndpoint.class);
                assertThat(context).doesNotHaveBean(SsfRevokedTokenValidator.class);
            });
    }

    @Test
    void failsWithoutTransmitterIssuer() {
        new WebApplicationContextRunner().withConfiguration(SSF_RECEIVER).run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                .hasMessageContaining("easyssf.receiver.transmitter-issuer");
        });
    }

    @Test
    void failsWhenTheAudienceOfTheSetsCannotBeKnown() {
        this.namedOnlyContextRunner
            .withPropertyValues("easyssf.receiver.transmitter-issuer=https://idp.example/realms/test")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.receiver.expected-audience")
                    .hasMessageContaining("easyssf.receiver.stream.management=receiver")
                    .hasMessageContaining("easyssf.receiver.stream.id")
                    .hasMessageContaining("easyssf.receiver.set-validation.allow-any-audience");
            });
        this.namedOnlyContextRunner
            .withPropertyValues("easyssf.receiver.transmitters.a.transmitter-issuer=https://a.example/realms/test")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.transmitters.a.expected-audience");
            });
    }

    @Test
    void startsWhenTheAudienceOfTheSetsIsConfiguredOrToldByTheStreamOrNotRequired() {
        WebApplicationContextRunner runner = this.namedOnlyContextRunner
            .withPropertyValues("easyssf.receiver.transmitter-issuer=https://idp.example/realms/test");
        runner.withPropertyValues("easyssf.receiver.expected-audience=https://receiver.example")
            .run((context) -> assertThat(context).hasNotFailed());
        runner.withPropertyValues("easyssf.receiver.stream.id=stream-1")
            .run((context) -> assertThat(context).hasNotFailed());
        runner
            .withPropertyValues("easyssf.receiver.stream.management=receiver",
                    "easyssf.receiver.push.delivery-endpoint-url=https://receiver.example/ssf/push")
            .run((context) -> assertThat(context).hasNotFailed());
        runner.withPropertyValues("easyssf.receiver.set-validation.allow-any-audience=true")
            .run((context) -> assertThat(context).hasNotFailed());
    }

    @Test
    void failsWithInvalidPushEndpointPath() {
        this.webContextRunner.withPropertyValues("easyssf.receiver.push.endpoint-path=ssf/push").run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("easyssf.receiver.push.endpoint-path");
        });
    }

    @Test
    void applicationCanProvideItsOwnStores() {
        this.webContextRunner.withUserConfiguration(CustomStoresConfiguration.class).run((context) -> {
            assertThat(context).hasSingleBean(SsfTokenRevocationStore.class);
            assertThat(context).doesNotHaveBean(InMemorySsfTokenRevocationStore.class);
            assertThat(context).hasSingleBean(SsfJtiDedupStore.class);
            assertThat(context).hasSingleBean(SsfSessionTerminator.class);
            assertThat(context.getBean(SsfSessionTerminator.class))
                .isSameAs(context.getBean("customSessionTerminator"));
        });
    }

    @Test
    void sessionsOfSpringSessionAreTerminatedInItsStoreIfItFindsThemByPrincipalName() {
        // sessions of the servlet container
        this.webContextRunner.run((context) -> assertThat(context).hasSingleBean(SsfSessionTerminator.class)
            .hasSingleBean(HttpSessionSsfSessionTerminator.class)
            .doesNotHaveBean(SsfPrincipalNameResolver.class));
        this.webContextRunner
            .withBean(FindByIndexNameSessionRepository.class, () -> mock(FindByIndexNameSessionRepository.class))
            .run((context) -> assertThat(context).hasNotFailed()
                .hasSingleBean(SsfSessionTerminator.class)
                .hasSingleBean(SpringSessionSsfSessionTerminator.class)
                .hasSingleBean(DefaultSsfPrincipalNameResolver.class)
                .doesNotHaveBean(HttpSessionSsfSessionTerminator.class));
        // a resolver and a terminator of the application take precedence
        SsfPrincipalNameResolver resolver = (subject) -> List.of();
        this.webContextRunner
            .withBean(FindByIndexNameSessionRepository.class, () -> mock(FindByIndexNameSessionRepository.class))
            .withBean(SsfPrincipalNameResolver.class, () -> resolver)
            .run((context) -> assertThat(context).hasSingleBean(SpringSessionSsfSessionTerminator.class)
                .doesNotHaveBean(DefaultSsfPrincipalNameResolver.class));
        this.webContextRunner.withUserConfiguration(CustomStoresConfiguration.class)
            .withBean(FindByIndexNameSessionRepository.class, () -> mock(FindByIndexNameSessionRepository.class))
            .run((context) -> assertThat(context).hasSingleBean(SsfSessionTerminator.class)
                .doesNotHaveBean(SpringSessionSsfSessionTerminator.class)
                .doesNotHaveBean(HttpSessionSsfSessionTerminator.class));
    }

    @Test
    void storeOfSpringSessionThatDoesNotFindSessionsByPrincipalNameIsWarnedAbout(CapturedOutput output) {
        this.webContextRunner
            .withBean(SessionRepository.class, () -> new MapSessionRepository(new ConcurrentHashMap<>()))
            .run((context) -> {
                assertThat(context).hasNotFailed().hasSingleBean(HttpSessionSsfSessionTerminator.class);
                assertThat(output).contains("does not find them by principal name");
            });
    }

    @Test
    void nonWebApplicationGetsNoPushEndpoint() {
        new ApplicationContextRunner().withConfiguration(SSF_RECEIVER)
            .withPropertyValues("easyssf.receiver.transmitter-issuer=https://idp.example/realms/test",
                    "easyssf.receiver.expected-audience=https://receiver.example")
            .run((context) -> {
                assertThat(context).hasSingleBean(SsfSetProcessor.class);
                assertThat(context).doesNotHaveBean(SsfPushEndpoint.class);
                assertThat(context).doesNotHaveBean(SsfSessionTerminator.class);
                assertThat(context).hasSingleBean(SsfRevokedTokenValidator.class);
            });
    }

    @Test
    void userAgentForCallsToTheTransmitterIsConfigurable() {
        this.webContextRunner
            .run((context) -> assertThat(context.getBean(JdkSsfHttpClient.class).getUserAgent()).isNull());
        this.webContextRunner.withPropertyValues("easyssf.receiver.http.user-agent=my-receiver/1.0")
            .run((context) -> assertThat(context.getBean(JdkSsfHttpClient.class).getUserAgent())
                .isEqualTo("my-receiver/1.0"));
    }

    @Test
    void responseSizeForCallsToTheTransmitterIsConfigurable() {
        this.webContextRunner.run((context) -> assertThat(context.getBean(JdkSsfHttpClient.class).getMaxResponseSize())
            .isEqualTo(4L * 1024 * 1024));
        this.webContextRunner.withPropertyValues("easyssf.receiver.http.max-response-size=64KB")
            .run((context) -> assertThat(context.getBean(JdkSsfHttpClient.class).getMaxResponseSize())
                .isEqualTo(64 * 1024));
    }

    @Test
    void transmitterIsCalledWithRestClientOfTheApplication() {
        try (TestTransmitter transmitter = new TestTransmitter()) {
            this.webContextRunner.withConfiguration(REST_CLIENT)
                .withUserConfiguration(RecordingRestClientCustomizerConfiguration.class)
                .withPropertyValues("easyssf.receiver.http.user-agent=my-receiver/1.0")
                .run((context) -> {
                    assertThat(context).hasSingleBean(SsfHttpClient.class).hasSingleBean(RestClientSsfHttpClient.class);
                    URI jwksUri = URI.create(transmitter.jwksUri());
                    assertThat(context.getBean(SsfHttpClient.class).execute(SsfHttpRequest.get(jwksUri)).status())
                        .isEqualTo(200);
                    // customizers of the application apply to the calls of the receiver
                    assertThat(context.getBean("requestedUris", List.class)).containsExactly(jwksUri);
                    assertThat(transmitter.lastUserAgent()).isEqualTo("my-receiver/1.0");
                });
        }
    }

    /**
     * How old a SET may be is said for all events, by family and by event type, and what
     * else an application demands of a SET is a SsfSetPolicy bean.
     */
    @Test
    void setsAreHeldToTheirMaximumAgeAndToThePoliciesOfTheApplication() {
        try (TestTransmitter transmitter = new TestTransmitter()) {
            String fresh = transmitter.set("CaepSessionRevoked", SsfSubjectIdentifiers.opaque("session-1"));
            String tenMinutesOld = transmitter
                .signSet(transmitter.setClaims("CaepSessionRevoked", SsfSubjectIdentifiers.opaque("session-1"))
                    .issueTime(Date.from(Instant.now().minusSeconds(600)))
                    .build());
            String oldCredentialChange = transmitter
                .signSet(transmitter.setClaims("CaepCredentialChange", SsfSubjectIdentifiers.opaque("user-1"))
                    .issueTime(Date.from(Instant.now().minusSeconds(600)))
                    .build());
            WebApplicationContextRunner runner = this.webContextRunner.withPropertyValues(
                    "easyssf.receiver.transmitter-issuer=" + transmitter.issuer(),
                    "easyssf.receiver.expected-audience=" + TestTransmitter.AUDIENCE);
            // any age by default
            runner
                .run((context) -> assertThat(context.getBean(SsfSetVerifier.class).verify(tenMinutesOld)).isNotNull());

            runner
                .withPropertyValues("easyssf.receiver.set-validation.max-age=1h",
                        "easyssf.receiver.set-validation.event-max-age.caep=30m",
                        "easyssf.receiver.set-validation.event-max-age.CaepSessionRevoked=5m")
                .run((context) -> {
                    SsfSetVerifier verifier = context.getBean(SsfSetVerifier.class);
                    assertThat(verifier.verify(fresh)).isNotNull();
                    assertThatExceptionOfType(SsfSetVerificationException.class)
                        .isThrownBy(() -> verifier.verify(tenMinutesOld))
                        .withMessageContaining("CaepSessionRevoked");
                    assertThat(verifier.verify(oldCredentialChange)).isNotNull();
                });
            runner.withPropertyValues("easyssf.receiver.set-validation.max-age=0s")
                .run((context) -> assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.receiver.set-validation.max-age"));

            runner.withBean(SsfSetPolicy.class, () -> (eventToken) -> {
                if (eventToken.events().containsKey(SsfEventTypes.CAEP_CREDENTIAL_CHANGE)) {
                    throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_REQUEST,
                            "No credential changes here");
                }
            }).run((context) -> {
                SsfSetVerifier verifier = context.getBean(SsfTransmitters.class).all().iterator().next().getVerifier();
                assertThat(verifier.verify(fresh)).isNotNull();
                assertThatExceptionOfType(SsfSetVerificationException.class)
                    .isThrownBy(() -> verifier.verify(oldCredentialChange))
                    .withMessage("No credential changes here");
            });
        }
    }

    /**
     * What the receiver demands of a SET holds for the verifier a transmitter has in the
     * end: one of the application as well, also one that only passes on to the verifier
     * of the library, and one a customizer puts in.
     */
    @Test
    void policiesHoldForAVerifierOfTheApplicationAsWell() {
        try (TestTransmitter transmitter = new TestTransmitter()) {
            String fresh = transmitter.set("CaepSessionRevoked", SsfSubjectIdentifiers.opaque("session-1"));
            String tenMinutesOld = transmitter
                .signSet(transmitter.setClaims("CaepSessionRevoked", SsfSubjectIdentifiers.opaque("session-1"))
                    .issueTime(Date.from(Instant.now().minusSeconds(600)))
                    .build());
            String credentialChange = transmitter.set("CaepCredentialChange", SsfSubjectIdentifiers.opaque("user-1"));
            NimbusSsfSetVerifier nimbus = new NimbusSsfSetVerifier(transmitter.issuer(), transmitter::jwksUri,
                    new JdkSsfHttpClient());
            nimbus.setExpectedAudience(TestTransmitter.AUDIENCE);
            List<String> asked = new ArrayList<>();
            WebApplicationContextRunner runner = this.webContextRunner
                .withPropertyValues("easyssf.receiver.transmitter-issuer=" + transmitter.issuer(),
                        "easyssf.receiver.expected-audience=" + TestTransmitter.AUDIENCE,
                        "easyssf.receiver.set-validation.max-age=5m")
                .withBean(SsfSetPolicy.class, () -> (eventToken) -> {
                    asked.add(eventToken.jti());
                    if (eventToken.events().containsKey(SsfEventTypes.CAEP_CREDENTIAL_CHANGE)) {
                        throw new SsfSetVerificationException(SsfSetVerificationException.INVALID_REQUEST,
                                "No credential changes here");
                    }
                });

            // a verifier of the application that passes on to one of the library
            runner.withBean(SsfSetVerifier.class, () -> nimbus::verify).run((context) -> {
                assertThat(context).hasNotFailed();
                SsfSetProcessor processor = context.getBean(SsfSetProcessor.class);
                assertThatExceptionOfType(SsfSetVerificationException.class)
                    .isThrownBy(() -> processor.process(credentialChange))
                    .withMessage("No credential changes here");
                // and the age the properties say
                assertThatExceptionOfType(SsfSetVerificationException.class)
                    .isThrownBy(() -> processor.process(tenMinutesOld))
                    .withMessageContaining("CaepSessionRevoked");
                asked.clear();
                processor.process(fresh);
                // once
                assertThat(asked).hasSize(1);
            });

            // the verifier of the library, made by the application: asked once as well
            runner.withBean(SsfSetVerifier.class, () -> nimbus).run((context) -> {
                SsfSetProcessor processor = context.getBean(SsfSetProcessor.class);
                assertThatExceptionOfType(SsfSetVerificationException.class)
                    .isThrownBy(() -> processor.process(tenMinutesOld));
                asked.clear();
                assertThatExceptionOfType(SsfSetVerificationException.class)
                    .isThrownBy(() -> processor.process(credentialChange));
                assertThat(asked).hasSize(1);
            });

            // and a verifier a customizer puts in the place of the one the starter made
            AtomicReference<SsfSetVerifier> ofTheStarter = new AtomicReference<>();
            runner.withBean(SsfTransmitterCustomizer.class, () -> (builder) -> {
                SsfSetVerifier made = builder.verifier();
                ofTheStarter.set(made);
                builder.verifier(made::verify);
            }).run((context) -> {
                // the age is asked about around the new verifier, and the one it passes
                // on to keeps it: that one is a bean as well and may be used on its own
                assertThat(((NimbusSsfSetVerifier) ofTheStarter.get()).getPolicies()).hasSize(1);
                SsfSetProcessor processor = context.getBean(SsfSetProcessor.class);
                asked.clear();
                assertThatExceptionOfType(SsfSetVerificationException.class)
                    .isThrownBy(() -> processor.process(credentialChange))
                    .withMessage("No credential changes here");
                assertThat(asked).hasSize(1);
                assertThatExceptionOfType(SsfSetVerificationException.class)
                    .isThrownBy(() -> processor.process(tenMinutesOld));
            });
        }
    }

    @Test
    void restClientOfTheApplicationCanBeLeftAlone() {
        this.webContextRunner.withConfiguration(REST_CLIENT)
            .withPropertyValues("easyssf.receiver.http.use-rest-client=false")
            .run((context) -> assertThat(context).hasSingleBean(SsfHttpClient.class)
                .hasSingleBean(JdkSsfHttpClient.class));
    }

    @Test
    void stateIsKeptInMemoryWithoutJdbcTemplate() {
        this.webContextRunner.run((context) -> {
            assertThat(context).hasSingleBean(InMemorySsfJtiDedupStore.class);
            assertThat(context).hasSingleBean(InMemorySsfTokenRevocationStore.class);
        });
    }

    @Test
    void stateIsKeptInTheDatabaseWhenApplicationHasJdbcTemplate() {
        this.webContextRunner.withConfiguration(JDBC).run((context) -> {
            assertThat(context).hasSingleBean(SsfJtiDedupStore.class).hasSingleBean(JdbcSsfJtiDedupStore.class);
            assertThat(context).hasSingleBean(SsfPollAckStore.class).hasSingleBean(JdbcSsfPollAckStore.class);
            assertThat(context).hasSingleBean(SsfTokenRevocationStore.class)
                .hasSingleBean(JdbcSsfTokenRevocationStore.class);
            // the tables are created in an embedded database
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM EASYSSF_PROCESSED_SET", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM EASYSSF_REVOCATION", Integer.class)).isZero();
        });
    }

    /**
     * The tables keep an issuer of 255 characters. A longer one is refused when the
     * application starts, and not with the first SET or poll; the stores in memory keep
     * any.
     */
    @Test
    void issuerTheTablesCannotKeepIsRefusedAtTheStartWithTheStoresInADatabase() {
        String issuer = "https://idp.example/" + "t".repeat(240);
        this.webContextRunner.withConfiguration(JDBC)
            .withPropertyValues("easyssf.receiver.transmitter-issuer=" + issuer)
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.receiver.transmitter-issuer")
                    .hasMessageContaining("255");
            });
        this.webContextRunner.withPropertyValues("easyssf.receiver.transmitter-issuer=" + issuer)
            .run((context) -> assertThat(context).hasNotFailed());
    }

    /**
     * A store that is not used refuses nothing: the one for acknowledgements is there
     * without a poller as well, and the one for processed SETs with de-duplication
     * switched off.
     */
    @Test
    void issuerTheTablesCannotKeepIsNotRefusedForAStoreThatIsNotUsed() {
        String issuer = "https://idp.example/" + "t".repeat(240);
        this.webContextRunner.withConfiguration(JDBC)
            .withPropertyValues("easyssf.receiver.transmitter-issuer=" + issuer, "easyssf.receiver.dedup.enabled=false")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(SsfTransmitters.class).all().get(0).getPoller()).isNull();
            });
    }

    @Test
    void issuerTheTablesCannotKeepIsRefusedUnderThePropertyThatNamesIt() {
        String issuer = "https://idp.example/" + "t".repeat(240);
        // without the transmitter of easyssf.receiver.*, which the other tests have
        WebApplicationContextRunner named = new WebApplicationContextRunner().withConfiguration(SSF_RECEIVER)
            .withConfiguration(
                    AutoConfigurations.of(DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
                            SecurityAutoConfiguration.class, ServletWebSecurityAutoConfiguration.class))
            .withConfiguration(JDBC);
        for (String name : List.of("default", "acme")) {
            String property = "easyssf.receiver.transmitters." + name + ".transmitter-issuer";
            named
                .withPropertyValues(property + "=" + issuer,
                        "easyssf.receiver.transmitters." + name + ".expected-audience=https://receiver.example")
                .run((context) -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause().hasMessageContaining(property);
                });
        }
    }

    @Test
    void jdbcStoresArePurgedPeriodicallyUnlessSwitchedOff() {
        this.webContextRunner.withConfiguration(JDBC).run((context) -> {
            JdbcSsfStoreCleanup cleanup = context.getBean(JdbcSsfStoreCleanup.class);
            assertThat(cleanup.isEnabled()).isTrue();
            assertThat(cleanup.isRunning()).isTrue();
        });
        this.webContextRunner.withConfiguration(JDBC)
            .withPropertyValues("easyssf.receiver.jdbc.cleanup-interval=0")
            .run((context) -> assertThat(context.getBean(JdbcSsfStoreCleanup.class).isRunning()).isFalse());
    }

    @Test
    void jdbcStoresUseConfiguredTablePrefix() {
        this.webContextRunner.withConfiguration(JDBC)
            .withPropertyValues("easyssf.receiver.jdbc.table-prefix=APP_")
            .run((context) -> assertThat(context.getBean(JdbcTemplate.class)
                .queryForObject("SELECT COUNT(*) FROM APP_REVOCATION", Integer.class)).isZero());
    }

    /**
     * A database that is compatible with another and reports a name of its own is taken
     * for the one the configuration names: its tables are the ones of that database.
     */
    @Test
    void databaseIsTakenForTheOneTheConfigurationNames() {
        this.webContextRunner.withConfiguration(JDBC)
            .withPropertyValues("easyssf.receiver.jdbc.database=postgresql")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(JdbcTemplate.class)
                    .queryForObject("SELECT COUNT(*) FROM EASYSSF_REVOCATION", Integer.class)).isZero();
            });
        // H2 does not know the collation the tables of SQL Server have: they were tried
        this.webContextRunner.withConfiguration(JDBC)
            .withPropertyValues("easyssf.receiver.jdbc.database=sqlserver")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("Latin1_General_100_BIN2");
            });
    }

    @Test
    void jdbcTablesAreBroughtToTheSchemaOfTheReleaseAndSayWhichVersionTheyAreAt() {
        this.webContextRunner.withConfiguration(JDBC).run((context) -> {
            assertThat(context).hasNotFailed();
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            // the migrations of the receiver, noted as its own
            assertThat(jdbc.queryForList(
                    "SELECT VERSION FROM EASYSSF_SCHEMA_VERSION WHERE COMPONENT = 'receiver' ORDER BY VERSION",
                    Integer.class))
                .containsExactly(1, 2);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM EASYSSF_SCHEMA_VERSION", Integer.class)).isEqualTo(2);
            // all tables of the stores
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM EASYSSF_POLL_ACK", Integer.class)).isZero();
        });
    }

    @Test
    void jdbcStoresCanBeSwitchedOff() {
        this.webContextRunner.withConfiguration(JDBC)
            .withPropertyValues("easyssf.receiver.jdbc.enabled=false")
            .run((context) -> {
                assertThat(context).hasSingleBean(InMemorySsfJtiDedupStore.class);
                assertThat(context).hasSingleBean(InMemorySsfTokenRevocationStore.class);
            });
    }

    @Test
    void failsOnStartupWhenTablesAreMissingAndNotToBeCreated() {
        this.webContextRunner.withConfiguration(JDBC)
            .withPropertyValues("easyssf.receiver.jdbc.initialize-schema=never")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("does not exist")
                    .hasMessageContaining("schema.sql")
                    .hasMessageContaining("easyssf.receiver.jdbc.enabled=false");
            });
    }

    @Test
    void storesOfTheApplicationTakePrecedenceOverJdbcStores() {
        this.webContextRunner.withConfiguration(JDBC)
            .withUserConfiguration(CustomStoresConfiguration.class)
            .run((context) -> {
                assertThat(context).doesNotHaveBean(JdbcSsfJtiDedupStore.class);
                assertThat(context).doesNotHaveBean(JdbcSsfTokenRevocationStore.class);
                assertThat(context).hasSingleBean(SsfTokenRevocationStore.class);
            });
    }

    @Test
    void streamIsNotLookedUpOrManagedByDefault() {
        this.webContextRunner.run((context) -> {
            assertThat(context).hasSingleBean(SsfStreamClient.class);
            assertThat(context).hasSingleBean(SsfReceiverStream.class);
            assertThat(context).doesNotHaveBean(SsfStreamRegistrar.class);
            assertThat(context).doesNotHaveBean(SsfPoller.class);
            assertThat(context).doesNotHaveBean(SsfReceiverMetrics.class);
        });
    }

    @Test
    void streamIsManagedByReceiverWhenAsked() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.stream.management=receiver",
                    "easyssf.receiver.push.delivery-endpoint-url=https://app.example/ssf/push")
            .run((context) -> assertThat(context).hasSingleBean(SsfStreamRegistrar.class));
    }

    @Test
    void streamCreatedAtTransmitterIsLookedUpWhenItsIdIsConfigured() {
        this.webContextRunner.withPropertyValues("easyssf.receiver.stream.id=stream-1")
            .run((context) -> assertThat(context).hasSingleBean(SsfStreamRegistrar.class));
    }

    @Test
    void pushStreamManagedByReceiverNeedsDeliveryEndpointUrl() {
        this.webContextRunner.withPropertyValues("easyssf.receiver.stream.management=receiver").run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("easyssf.receiver.push.delivery-endpoint-url");
        });
    }

    @Test
    void pollDeliveryReplacesPushEndpoint() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.delivery-method=poll", "easyssf.receiver.poll.auto-startup=false",
                    "easyssf.receiver.poll.endpoint-url=https://idp.example/realms/test/poll")
            .run((context) -> {
                assertThat(context).hasSingleBean(SsfPoller.class);
                assertThat(context.getBean(SsfPoller.class).isRunning()).isFalse();
                assertThat(context).doesNotHaveBean(SsfPushEndpoint.class);
                assertThat(context).doesNotHaveBean("ssfPushSecurityFilterChain");
                assertThat(context).hasBean("defaultSecurityFilterChain");
            });
    }

    @Test
    void pollEndpointWithoutTlsIsRefusedUnlessInsecureHttpIsAllowed() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.delivery-method=poll", "easyssf.receiver.poll.auto-startup=false",
                    "easyssf.receiver.poll.endpoint-url=http://idp.example/realms/test/poll")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.receiver.poll.endpoint-url")
                    .hasMessageContaining("must use https");
            });
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.delivery-method=poll", "easyssf.receiver.poll.auto-startup=false",
                    "easyssf.receiver.poll.endpoint-url=http://idp.example/realms/test/poll",
                    "easyssf.receiver.allow-insecure-http=true")
            .run((context) -> assertThat(context).hasSingleBean(SsfPoller.class));
    }

    @Test
    void pollDeliveryNeedsPollEndpoint() {
        this.webContextRunner.withPropertyValues("easyssf.receiver.delivery-method=poll").run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("easyssf.receiver.poll.endpoint-url");
        });
    }

    @Test
    void clientRegistrationThatIsNotThereIsRefused() {
        WebApplicationContextRunner runner = this.webContextRunner
            .withConfiguration(AutoConfigurations.of(SsfReceiverClientRegistrationAutoConfiguration.class))
            .withPropertyValues("easyssf.receiver.oauth2.client-registration=keycloak");
        // no client registrations at all
        runner.run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("easyssf.receiver.oauth2.client-registration");
        });
        // none of that name
        runner.withUserConfiguration(ClientRegistrationConfiguration.class)
            .withPropertyValues("easyssf.receiver.oauth2.client-registration=other")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.oauth2.client-registration")
                    .hasMessageContaining("spring.security.oauth2.client.registration");
            });
        // nothing reads the registration without the auto-configuration for it, as in an
        // application without Spring Security's OAuth 2.0 client
        this.webContextRunner.withPropertyValues("easyssf.receiver.oauth2.client-registration=keycloak")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.oauth2.client-registration");
            });
    }

    @Test
    void clientRegistrationGivesTheTokenEndpointAndTheCredentialsOfTheClient() {
        WebApplicationContextRunner runner = this.webContextRunner
            .withConfiguration(AutoConfigurations.of(SsfReceiverClientRegistrationAutoConfiguration.class))
            .withUserConfiguration(TokenEndpointConfiguration.class, ClientRegistrationConfiguration.class)
            .withPropertyValues("easyssf.receiver.oauth2.client-registration=keycloak",
                    "easyssf.receiver.oauth2.scopes=ssf.manage");
        runner.run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SsfTransmitterTokenProvider.class).getAccessToken()).isEqualTo("t-1");
            SsfHttpRequest request = (SsfHttpRequest) context.getBean("tokenRequests", List.class).get(0);
            assertThat(request.uri()).hasToString("https://idp.example/realms/test/token");
            assertThat(request.headers()).containsEntry("Authorization", "Basic "
                    + Base64.getEncoder().encodeToString("web-app:web-app-secret".getBytes(StandardCharsets.UTF_8)));
            // the scopes of the receiver, not the ones users log in with
            assertThat(request.body()).contains("scope=ssf.manage").doesNotContain("openid");
        });
        // what the receiver is told itself stays
        runner
            .withPropertyValues("easyssf.receiver.oauth2.client-id=stream-manager",
                    "easyssf.receiver.oauth2.client-secret=another")
            .run((context) -> {
                assertThat(context.getBean(SsfTransmitterTokenProvider.class).getAccessToken()).isEqualTo("t-1");
                SsfHttpRequest request = (SsfHttpRequest) context.getBean("tokenRequests", List.class).get(0);
                assertThat(request.headers()).containsEntry("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString("stream-manager:another".getBytes(StandardCharsets.UTF_8)));
            });
    }

    @Test
    void oauth2TokenUriNeedsClientCredentials() {
        this.webContextRunner.withPropertyValues("easyssf.receiver.oauth2.token-uri=https://idp.example/token")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.oauth2.client-id");
            });
    }

    @Test
    void oauth2TokenUriNeedsClientIdButNoSecretWithTlsClientAuthentication() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.oauth2.token-uri=https://idp.example/token",
                    "easyssf.receiver.oauth2.client-authentication-method=tls-client-auth")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.oauth2.client-id");
            });
        this.webContextRunner.withUserConfiguration(TokenEndpointConfiguration.class)
            .withPropertyValues("easyssf.receiver.oauth2.token-uri=https://idp.example/token",
                    "easyssf.receiver.oauth2.client-id=receiver",
                    "easyssf.receiver.oauth2.client-authentication-method=tls-client-auth")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(SsfTransmitterTokenProvider.class).getAccessToken()).isEqualTo("t-1");
                // RFC 8705, section 2: client_id in the request, no secret
                SsfHttpRequest request = (SsfHttpRequest) context.getBean("tokenRequests", List.class).get(0);
                assertThat(request.body()).isEqualTo("grant_type=client_credentials&client_id=receiver");
                assertThat(request.headers()).doesNotContainKey("Authorization");
            });
    }

    @Test
    void privateKeyJwtNeedsAPrivateKeyThatCanBeReadAndAnAlgorithmThatFitsIt(@TempDir Path directory) throws Exception {
        WebApplicationContextRunner runner = this.webContextRunner.withPropertyValues(
                "easyssf.receiver.oauth2.token-uri=https://idp.example/token",
                "easyssf.receiver.oauth2.client-id=receiver",
                "easyssf.receiver.oauth2.client-authentication-method=private-key-jwt");
        runner.run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("easyssf.receiver.oauth2.private-key-jwt.private-key");
        });
        runner
            .withPropertyValues(
                    "easyssf.receiver.oauth2.private-key-jwt.private-key=file:" + directory.resolve("missing.key"))
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("could not be read");
            });
        runner
            .withPropertyValues("easyssf.receiver.oauth2.private-key-jwt.private-key=" + pem(rsaKeyPair()),
                    "easyssf.receiver.oauth2.private-key-jwt.algorithm=ES256")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.oauth2.private-key-jwt.algorithm")
                    .hasMessageNotContaining("PRIVATE KEY");
            });
    }

    @Test
    void privateKeyJwtSignsTheClientAssertionWithTheConfiguredKey(@TempDir Path directory) throws Exception {
        KeyPair keyPair = rsaKeyPair();
        Path keyFile = Files.writeString(directory.resolve("receiver.key"), pem(keyPair));
        // the key from a file and as the value of the property
        for (String privateKey : List.of("file:" + keyFile, pem(keyPair))) {
            this.webContextRunner.withUserConfiguration(TokenEndpointConfiguration.class)
                .withPropertyValues("easyssf.receiver.oauth2.token-uri=https://idp.example/token",
                        "easyssf.receiver.oauth2.client-id=receiver",
                        "easyssf.receiver.oauth2.client-authentication-method=private-key-jwt",
                        "easyssf.receiver.oauth2.private-key-jwt.private-key=" + privateKey,
                        "easyssf.receiver.oauth2.private-key-jwt.key-id=key-1",
                        "easyssf.receiver.oauth2.private-key-jwt.algorithm=PS256",
                        "easyssf.receiver.oauth2.private-key-jwt.audience=https://idp.example")
                .run((context) -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(SsfTransmitterTokenProvider.class).getAccessToken()).isEqualTo("t-1");
                    SsfHttpRequest request = (SsfHttpRequest) context.getBean("tokenRequests", List.class).get(0);
                    assertThat(request.headers()).doesNotContainKey("Authorization");
                    assertThat(request.body()).contains("client_id=receiver").doesNotContain("client_secret");
                    String encoded = request.body().substring(request.body().indexOf("client_assertion=") + 17);
                    SignedJWT assertion = SignedJWT.parse(URLDecoder.decode(encoded, StandardCharsets.UTF_8));
                    assertThat(assertion.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.PS256);
                    assertThat(assertion.getHeader().getKeyID()).isEqualTo("key-1");
                    assertThat(assertion.verify(new RSASSAVerifier((RSAPublicKey) keyPair.getPublic()))).isTrue();
                    assertThat(assertion.getJWTClaimsSet().getIssuer()).isEqualTo("receiver");
                    assertThat(assertion.getJWTClaimsSet().getAudience()).containsExactly("https://idp.example");
                });
        }
    }

    @Test
    void privateKeyJwtCertificateHasToBeReadableAndTheOneOfTheKey(@TempDir Path directory) throws Exception {
        TestTlsIdentity receiver = TestTlsIdentity.create(directory, "receiver");
        TestTlsIdentity other = TestTlsIdentity.create(directory, "other");
        WebApplicationContextRunner runner = this.webContextRunner.withPropertyValues(
                "easyssf.receiver.oauth2.token-uri=https://idp.example/token",
                "easyssf.receiver.oauth2.client-id=receiver",
                "easyssf.receiver.oauth2.client-authentication-method=private-key-jwt",
                "easyssf.receiver.oauth2.private-key-jwt.private-key="
                        + pem("PRIVATE KEY", receiver.privateKey().getEncoded()));
        runner
            .withPropertyValues(
                    "easyssf.receiver.oauth2.private-key-jwt.certificate=file:" + directory.resolve("missing.crt"))
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.oauth2.private-key-jwt.certificate")
                    .hasMessageContaining("could not be used");
            });
        runner
            .withPropertyValues("easyssf.receiver.oauth2.private-key-jwt.certificate="
                    + pem("CERTIFICATE", other.certificate().getEncoded()))
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.oauth2.private-key-jwt.certificate")
                    .hasMessageContaining("not the one of the private key");
            });
    }

    @Test
    void privateKeyJwtNamesTheConfiguredCertificateInTheClientAssertion(@TempDir Path directory) throws Exception {
        TestTlsIdentity receiver = TestTlsIdentity.create(directory, "receiver");
        String certificatePem = pem("CERTIFICATE", receiver.certificate().getEncoded());
        Path certificateFile = Files.writeString(directory.resolve("receiver.crt"), certificatePem);
        String thumbprint = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(receiver.certificate().getEncoded()));
        // the certificate from a file and as the value of the property
        for (String certificate : List.of("file:" + certificateFile, certificatePem)) {
            this.webContextRunner.withUserConfiguration(TokenEndpointConfiguration.class)
                .withPropertyValues("easyssf.receiver.oauth2.token-uri=https://idp.example/token",
                        "easyssf.receiver.oauth2.client-id=receiver",
                        "easyssf.receiver.oauth2.client-authentication-method=private-key-jwt",
                        "easyssf.receiver.oauth2.private-key-jwt.private-key="
                                + pem("PRIVATE KEY", receiver.privateKey().getEncoded()),
                        "easyssf.receiver.oauth2.private-key-jwt.certificate=" + certificate)
                .run((context) -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(SsfTransmitterTokenProvider.class).getAccessToken()).isEqualTo("t-1");
                    SsfHttpRequest request = (SsfHttpRequest) context.getBean("tokenRequests", List.class).get(0);
                    String encoded = request.body().substring(request.body().indexOf("client_assertion=") + 17);
                    SignedJWT assertion = SignedJWT.parse(URLDecoder.decode(encoded, StandardCharsets.UTF_8));
                    assertThat(assertion.getHeader().toJSONObject()).containsEntry("x5t#S256", thumbprint)
                        .containsEntry("typ", "JWT")
                        .doesNotContainKey("kid");
                });
        }
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }

    @Test
    void clientAssertionNeedsAFileOrAProviderOfTheApplication() {
        this.webContextRunner
            .withPropertyValues("easyssf.receiver.oauth2.token-uri=https://idp.example/token",
                    "easyssf.receiver.oauth2.client-authentication-method=client-assertion")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.receiver.oauth2.client-assertion.file")
                    .hasMessageContaining("SsfClientAssertionProvider");
            });
    }

    @Test
    void clientAssertionComesFromTheFileOrTheProviderOfTheApplication(@TempDir Path directory) throws Exception {
        Path file = Files.writeString(directory.resolve("token"), "from.the.file\n");
        WebApplicationContextRunner runner = this.webContextRunner
            .withUserConfiguration(TokenEndpointConfiguration.class)
            .withBean(SsfClientAssertionProvider.class, () -> () -> "from.the.bean")
            .withPropertyValues("easyssf.receiver.oauth2.token-uri=https://idp.example/token",
                    "easyssf.receiver.oauth2.client-authentication-method=client-assertion");
        // no client id configured: the assertion tells the client
        runner.run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SsfTransmitterTokenProvider.class).getAccessToken()).isEqualTo("t-1");
            SsfHttpRequest request = (SsfHttpRequest) context.getBean("tokenRequests", List.class).get(0);
            assertThat(request.headers()).doesNotContainKey("Authorization");
            assertThat(request.body()).isEqualTo("grant_type=client_credentials&client_assertion_type="
                    + "urn%3Aietf%3Aparams%3Aoauth%3Aclient-assertion-type%3Ajwt-bearer"
                    + "&client_assertion=from.the.bean");
        });
        runner
            .withPropertyValues("easyssf.receiver.oauth2.client-id=receiver",
                    "easyssf.receiver.oauth2.client-assertion.file=" + file)
            .run((context) -> {
                assertThat(context).hasNotFailed();
                context.getBean(SsfTransmitterTokenProvider.class).getAccessToken();
                SsfHttpRequest request = (SsfHttpRequest) context.getBean("tokenRequests", List.class).get(0);
                assertThat(request.body()).contains("client_id=receiver").endsWith("&client_assertion=from.the.file");
            });
    }

    private static KeyPair rsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String pem(KeyPair keyPair) {
        return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(keyPair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    @Test
    void failsWhenTheSslBundleForCallsToTheTransmitterDoesNotExist() {
        this.webContextRunner.withPropertyValues("easyssf.receiver.http.ssl.bundle=receiver").run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("easyssf.receiver.http.ssl.bundle")
                .hasMessageContaining("spring.ssl.bundle");
        });
        this.webContextRunner.withUserConfiguration(SslBundleConfiguration.class)
            .withConfiguration(REST_CLIENT)
            .withPropertyValues("easyssf.receiver.http.ssl.bundle=other")
            .run((context) -> assertThat(context).hasFailed());
    }

    @Test
    void sslBundleAppliesToTheJdkClientTheRestClientAndTheLongPollClient() {
        // none configured: the bundles of the application are left alone
        this.webContextRunner.withUserConfiguration(SslBundleConfiguration.class).run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(RecordingSslBundle.class).uses()).isZero();
        });
        this.webContextRunner.withUserConfiguration(SslBundleConfiguration.class)
            .withPropertyValues("easyssf.receiver.http.ssl.bundle=receiver")
            .run((context) -> {
                assertThat(context).hasNotFailed().hasSingleBean(JdkSsfHttpClient.class);
                assertThat(context.getBean(RecordingSslBundle.class).uses()).isEqualTo(1);
            });
        this.webContextRunner.withUserConfiguration(SslBundleConfiguration.class)
            .withConfiguration(REST_CLIENT)
            .withPropertyValues("easyssf.receiver.http.ssl.bundle=receiver")
            .run((context) -> {
                assertThat(context).hasNotFailed().hasSingleBean(RestClientSsfHttpClient.class);
                assertThat(context.getBean(RecordingSslBundle.class).uses()).isEqualTo(1);
            });
        // the JDK client of a long poll presents the certificate as the RestClient does:
        // an access token bound to it is of no use otherwise (RFC 8705, section 3)
        this.webContextRunner.withUserConfiguration(SslBundleConfiguration.class)
            .withConfiguration(REST_CLIENT)
            .withPropertyValues("easyssf.receiver.http.ssl.bundle=receiver", "easyssf.receiver.delivery-method=poll",
                    "easyssf.receiver.poll.endpoint-url=https://idp.example/realms/test/poll",
                    "easyssf.receiver.poll.long-polling=true", "easyssf.receiver.poll.auto-startup=false")
            .run((context) -> {
                assertThat(context).hasNotFailed().hasSingleBean(RestClientSsfHttpClient.class);
                assertThat(context.getBean(RecordingSslBundle.class).uses()).isEqualTo(2);
            });
    }

    @Test
    void recordsMetricsWhenApplicationHasMeterRegistry() {
        this.webContextRunner.withUserConfiguration(MeterRegistryConfiguration.class)
            .run((context) -> assertThat(context).hasSingleBean(MicrometerSsfReceiverMetrics.class));
        this.webContextRunner.withUserConfiguration(MeterRegistryConfiguration.class)
            .withPropertyValues("easyssf.receiver.metrics.enabled=false")
            .run((context) -> assertThat(context).doesNotHaveBean(SsfReceiverMetrics.class));
    }

    private static List<String> filterChainNames(org.springframework.context.ApplicationContext context) {
        return context.getBeanProvider(SecurityFilterChain.class)
            .orderedStream()
            .map((filterChain) -> context.getBeansOfType(SecurityFilterChain.class)
                .entrySet()
                .stream()
                .filter((entry) -> entry.getValue() == filterChain)
                .map(java.util.Map.Entry::getKey)
                .findFirst()
                .orElseThrow())
            .toList();
    }

    @Configuration(proxyBeanMethods = false)
    static class ApplicationSecurityConfiguration {

        @Bean
        SecurityFilterChain applicationSecurityFilterChain(HttpSecurity http) {
            http.authorizeHttpRequests((requests) -> requests.anyRequest().authenticated());
            return http.build();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class EventActionsConfiguration {

        @Bean
        List<String> appliedActions() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        List<SsfSubject> terminatedSubjects() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        SsfSessionTerminator recordingSessionTerminator(List<SsfSubject> terminatedSubjects) {
            return (subject) -> {
                terminatedSubjects.add(subject);
                return 1;
            };
        }

        @Bean
        SsfEventAction lockAccount(List<String> appliedActions) {
            return action("lock-account", appliedActions);
        }

        /**
         * In place of the action of the starter with that name.
         */
        @Bean
        SsfEventAction logoutUser(List<String> appliedActions) {
            return action("logout-user", appliedActions);
        }

        private static SsfEventAction action(String name, List<String> applied) {
            return new SsfEventAction() {
                @Override
                public String name() {
                    return name;
                }

                @Override
                public void apply(SsfEvent event, SsfEventContext eventContext) {
                    applied.add(name + " " + event.alias());
                }
            };
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class ClientRegistrationConfiguration {

        /**
         * The client users log in as, with endpoints that are given and not read from the
         * issuer.
         */
        @Bean
        ClientRegistrationRepository clientRegistrationRepository() {
            return new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("keycloak")
                .clientId("web-app")
                .clientSecret("web-app-secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid", "profile")
                .authorizationUri("https://idp.example/realms/test/auth")
                .tokenUri("https://idp.example/realms/test/token")
                .build());
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class TokenEndpointConfiguration {

        @Bean
        List<SsfHttpRequest> tokenRequests() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        SsfHttpClient tokenEndpoint(List<SsfHttpRequest> tokenRequests) {
            return (request) -> {
                tokenRequests.add(request);
                return new SsfHttpResponse(200, Map.of(), "{\"access_token\":\"t-1\",\"expires_in\":300}");
            };
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class EmptyPollResponseConfiguration {

        /**
         * A transmitter that answers every request with 200 and no body.
         */
        @Bean
        SsfHttpClient emptyResponses() {
            return (request) -> new SsfHttpResponse(200, Map.of(), "");
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class SslBundleConfiguration {

        @Bean
        RecordingSslBundle receiverSslBundle() {
            return new RecordingSslBundle();
        }

        @Bean
        SslBundles sslBundles(RecordingSslBundle receiverSslBundle) {
            return new DefaultSslBundleRegistry("receiver", receiverSslBundle);
        }

    }

    /**
     * Counts the SSL contexts made of it, one for every HTTP client it is given to.
     */
    static class RecordingSslBundle implements SslBundle {

        private final SslBundle bundle = SslBundle.of(SslStoreBundle.NONE);

        private final AtomicInteger uses = new AtomicInteger();

        int uses() {
            return this.uses.get();
        }

        @Override
        public SSLContext createSslContext() {
            this.uses.incrementAndGet();
            return this.bundle.createSslContext();
        }

        @Override
        public SslStoreBundle getStores() {
            return this.bundle.getStores();
        }

        @Override
        public SslBundleKey getKey() {
            return this.bundle.getKey();
        }

        @Override
        public SslOptions getOptions() {
            return this.bundle.getOptions();
        }

        @Override
        public String getProtocol() {
            return this.bundle.getProtocol();
        }

        @Override
        public SslManagerBundle getManagers() {
            return this.bundle.getManagers();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class RecordingRestClientCustomizerConfiguration {

        @Bean
        List<URI> requestedUris() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        RestClientCustomizer recordingRestClientCustomizer(List<URI> requestedUris) {
            return (builder) -> builder.requestInterceptor((request, body, execution) -> {
                requestedUris.add(request.getURI());
                return execution.execute(request, body);
            });
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class MeterRegistryConfiguration {

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class CustomStoresConfiguration {

        @Bean
        SsfTokenRevocationStore customRevocationStore() {
            return mock(SsfTokenRevocationStore.class);
        }

        @Bean
        SsfJtiDedupStore customDedupStore() {
            return mock(SsfJtiDedupStore.class);
        }

        @Bean
        SsfSessionTerminator customSessionTerminator() {
            return (subject) -> 0;
        }

    }

}
