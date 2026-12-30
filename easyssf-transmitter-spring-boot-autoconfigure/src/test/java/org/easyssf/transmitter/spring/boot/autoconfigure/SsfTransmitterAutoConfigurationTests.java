package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventFamily;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.core.event.SsfSubjectIdentifiers;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.stream.SsfStreamRequest;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.SsfTransmitterCustomizer;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticatorContribution;
import org.easyssf.transmitter.auth.oauth2.SsfOAuth2Settings;
import org.easyssf.transmitter.delivery.push.JdkSsfSetPusher;
import org.easyssf.transmitter.delivery.push.SsfHttpSetPusher;
import org.easyssf.transmitter.delivery.push.SsfPushAuthorizer;
import org.easyssf.transmitter.delivery.push.SsfSetPusher;
import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.observation.MicrometerSsfTransmitterObservations;
import org.easyssf.transmitter.observation.SsfTransmitterObservations;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.registry.SsfTransmitterResolver;
import org.easyssf.transmitter.registry.SsfTransmitters;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.set.SsfSetSigner;
import org.easyssf.transmitter.settings.SsfTransmitterSettings;
import org.easyssf.transmitter.spring.boot.web.SsfTransmitterMvcEndpoints;
import org.easyssf.transmitter.stream.InMemorySsfStreamStore;
import org.easyssf.transmitter.stream.SsfPushEndpointPolicy;
import org.easyssf.transmitter.stream.SsfStreamStore;
import org.easyssf.transmitter.stream.SsfTransmitterException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.SignedJWT;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class SsfTransmitterAutoConfigurationTests {

    private static final String ISSUER = "https://idp.example/tenants/acme";

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withConfiguration(AutoConfigurations
        .of(SsfTransmitterAutoConfiguration.class, SsfTransmitterEndpointsAutoConfiguration.class));

    private final ApplicationContextRunner authorizationServer = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SsfTransmitterAuthorizationServerAutoConfiguration.class,
                SsfTransmitterAutoConfiguration.class))
        .withUserConfiguration(AuthorizationServer.class);

    private final ApplicationContextRunner clientOfOtherIssuers = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(SsfTransmitterOAuth2AutoConfiguration.class,
                SsfTransmitterAutoConfiguration.class))
        .withUserConfiguration(OAuth2Client.class);

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void issuerWithUserInformationIsRefusedWithoutShowingIt(CapturedOutput output) {
        this.runner.withPropertyValues("easyssf.transmitter.issuer=https://user:issuer-secret@idp.example")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("must not have user information")
                    .hasMessageNotContaining("issuer-secret");
                assertThat(output).doesNotContain("issuer-secret");
            });
    }

    @Test
    void refusedUrlOfTheTransmitterHidesItsQuery() {
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER + "?key=issuer-secret").run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .hasMessageContaining("easyssf.transmitter.issuer")
                .message()
                .doesNotContain("issuer-secret");
        });
    }

    @Test
    void refusedUrlOfIntrospectionWithoutAnIssuerHidesItsQuery() {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.introspection.uri=https://idp.example/check?key=intro-secret")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("acme.introspection.uri")
                    .message()
                    .doesNotContain("intro-secret");
            });
    }

    @Test
    void refusedUrlsOfMultipleIntrospectionIssuersHideQueries() {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.one.issuer-uri=https://one.example?key=first-secret",
                    "easyssf.transmitter.receivers.one.introspection.uri=https://one.example/check",
                    "easyssf.transmitter.receivers.one.introspection.client-id=client",
                    "easyssf.transmitter.receivers.one.introspection.client-secret=demo",
                    "easyssf.transmitter.receivers.two.issuer-uri=https://two.example?key=second-secret",
                    "easyssf.transmitter.receivers.two.introspection.uri=https://two.example/check",
                    "easyssf.transmitter.receivers.two.introspection.client-id=client",
                    "easyssf.transmitter.receivers.two.introspection.client-secret=demo")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("more than one authorization server")
                    .message()
                    .doesNotContain("first-secret", "second-secret");
            });
    }

    @Test
    void subjectManagementCanBeSwitchedOff() {
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.subject-management-enabled=false")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                assertThat(transmitter.getSettings().subjectManagementEnabled()).isFalse();
                assertThat(transmitter.metadata().claims()).doesNotContainKeys("add_subject_endpoint",
                        "remove_subject_endpoint");
            });
        // with 'none' the application registers the subjects itself: started, not refused
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.subject-management-enabled=false", "easyssf.transmitter.default-subjects=none")
            .run((context) -> assertThat(context).hasNotFailed());
    }

    @Test
    void refusesAnIssuerThatIsNoHttpsUrl() {
        this.runner.withPropertyValues("easyssf.transmitter.issuer=http://idp.example").run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                .hasMessageContaining("easyssf.transmitter.issuer");
        });
    }

    /**
     * The receivers of the configuration are checked whatever store there is: a store of
     * the application is not written to, and what is wrong with a receiver would go
     * unnoticed there.
     */
    @Test
    void refusesAReceiverOfAProfileTheTransmitterDoesNotSpeakAlsoWithAStoreOfTheApplication() {
        this.runner.withUserConfiguration(OwnRegistrationStore.class)
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.access-token=token",
                    "easyssf.transmitter.receivers.acme.profile=sse-caep")
            .run((context) -> {
                assertThat(context).hasFailed();
                // thrown once all beans are there, by nothing that wraps it
                assertThat(context.getStartupFailure()).isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.transmitter.receivers.acme.profile");
            });
    }

    /**
     * The largest request body of the properties holds for the endpoints an application
     * declares itself as well, unless it gave them a limit of their own.
     */
    @Test
    void requestSizeOfThePropertiesHoldsForTheEndpointsOfTheApplication() {
        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SsfTransmitterAutoConfiguration.class,
                    SsfTransmitterEndpointsAutoConfiguration.class))
            .withUserConfiguration(OwnEndpoints.class)
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.access-token=token",
                    "easyssf.transmitter.endpoints.max-request-size=4KB")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(SsfTransmitterEndpoints.class).getMaxRequestSize()).isEqualTo(4096);
            });
    }

    @Test
    void refusesAReceiverWithoutAccessToken() {
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.audience=https://acme.example")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.transmitter.receivers.acme.access-token");
            });
    }

    @Test
    void refusesAReceiverThatIsAClientOfAnAuthorizationServerThatHasNoSuchClient() {
        this.authorizationServer
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.client-id=no-such-client")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.transmitter.receivers.acme.client-id");
            });
    }

    @Test
    void refusesTwoReceiversThatAreTheSameClient() {
        this.authorizationServer
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.client-id=client-1",
                    "easyssf.transmitter.receivers.other.client-id=client-1")
            .run((context) -> assertThat(context).hasFailed());
    }

    @Test
    void refusesAReceiverWithATokenThatIsAClientAsWell() {
        this.authorizationServer
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.client-id=client-1",
                    "easyssf.transmitter.receivers.acme.access-token=secret")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.transmitter.receivers.acme.access-token");
            });
    }

    @Test
    void clientsOfTheAuthorizationServerAreReceiversWithTheirOwnSettings() {
        this.authorizationServer
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.events-supported=CaepSessionRevoked,CaepCredentialChange",
                    // named after its client
                    "easyssf.transmitter.receivers.client-1.events=CaepCredentialChange",
                    "easyssf.transmitter.receivers.client-1.delivery-methods=poll",
                    "easyssf.transmitter.receivers.client-1.audience=https://one.example",
                    // named otherwise
                    "easyssf.transmitter.receivers.acme.client-id=client-2",
                    "easyssf.transmitter.receivers.acme.access=read",
                    // and one with a token next to them
                    "easyssf.transmitter.receivers.fixed.access-token=secret")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                SsfReceiverRegistration one = transmitter.receiverRegistration("client-1").orElseThrow();
                assertThat(one.clientId()).hasValue("client-1");
                assertThat(one.events()).hasValue(List.of(SsfEventTypes.resolve("CaepCredentialChange")));
                assertThat(one.deliveryMethods()).hasValue(Set.of(SsfDeliveryMethod.POLL));
                assertThat(one.audience()).containsExactly("https://one.example");
                SsfReceiverRegistration two = transmitter.receiverRegistration("acme").orElseThrow();
                assertThat(two.clientId()).hasValue("client-2");
                assertThat(two.events()).isEmpty();
                assertThat(two.deliveryMethods()).isEmpty();
                assertThat(transmitter.receiverRegistration("fixed").orElseThrow().clientId()).isEmpty();
                // found from the client as well, which is what authenticates a request
                // does
                assertThat(context.getBean(SsfReceiverRegistrationStore.class).findByClientId(ISSUER, "client-2"))
                    .map(SsfReceiverRegistration::name)
                    .hasValue("acme");

                OAuth2AuthorizationService authorizations = context.getBean(OAuth2AuthorizationService.class);
                RegisteredClientRepository clients = context.getBean(RegisteredClientRepository.class);
                issue(authorizations, clients.findByClientId("client-2"), "token-2");
                issue(authorizations, clients.findByClientId("client-3"), "token-3");
                SsfReceiverAuthenticator authenticator = context.getBean(SsfReceiverAuthenticator.class);
                SsfReceiverAuthenticator.Result acme = authenticator.authenticate(ISSUER, "Bearer token-2");
                assertThat(acme.receiver()).isEqualTo("acme");
                assertThat(acme.access()).isEqualTo(SsfReceiverAccess.READ);
                // a client nothing is said about is a receiver of its own name
                SsfReceiverAuthenticator.Result other = authenticator.authenticate(ISSUER, "Bearer token-3");
                assertThat(other.receiver()).isEqualTo("client-3");
                assertThat(other.access()).isEqualTo(SsfReceiverAccess.MANAGE);
                assertThat(authenticator.authenticate(ISSUER, "Bearer secret").receiver()).isEqualTo("fixed");
            });
    }

    @Test
    void onlyConfiguredClientsAreReceiversWhereThatIsAsked() {
        this.authorizationServer
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.client-1.events=CaepCredentialChange",
                    "easyssf.transmitter.authorization-server.configured-clients-only=true")
            .run((context) -> {
                OAuth2AuthorizationService authorizations = context.getBean(OAuth2AuthorizationService.class);
                RegisteredClientRepository clients = context.getBean(RegisteredClientRepository.class);
                issue(authorizations, clients.findByClientId("client-1"), "token-1");
                issue(authorizations, clients.findByClientId("client-3"), "token-3");
                SsfReceiverAuthenticator authenticator = context.getBean(SsfReceiverAuthenticator.class);
                assertThat(authenticator.authenticate(ISSUER, "Bearer token-3").access())
                    .isEqualTo(SsfReceiverAccess.NONE);
                assertThat(authenticator.authenticate(ISSUER, "Bearer token-1").access())
                    .isEqualTo(SsfReceiverAccess.MANAGE);
            });
    }

    @Test
    void refusesAReceiverOfAClientRegistrationThatIsNotThere() {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.client-registration=no-such-registration")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.transmitter.receivers.acme.client-registration");
            });
    }

    @Test
    void refusesIntrospectionForAReceiverThatIsNoClientOfAnotherAuthorizationServer() {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.fixed.access-token=secret",
                    "easyssf.transmitter.receivers.fixed.introspection.uri=https://login.acme.example/introspect")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.transmitter.receivers.fixed.introspection.uri");
            });
    }

    @Test
    void refusesAnIntrospectionEndpointWithoutTlsOrWithoutTheClientThatCallsIt() {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.issuer-uri=https://login.acme.example",
                    "easyssf.transmitter.receivers.acme.introspection.uri=http://login.acme.example/introspect",
                    "easyssf.transmitter.receivers.acme.introspection.client-id=transmitter",
                    "easyssf.transmitter.receivers.acme.introspection.client-secret=s3cret")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.transmitter.receivers.acme.introspection.uri");
            });
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.issuer-uri=https://login.acme.example",
                    "easyssf.transmitter.receivers.acme.introspection.uri=https://login.acme.example/introspect",
                    "easyssf.transmitter.receivers.acme.introspection.client-id=transmitter")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.transmitter.receivers.acme.introspection.client-secret");
            });
    }

    @Test
    void refusesTwoWaysToAskOneAuthorizationServer() {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.one.issuer-uri=https://login.acme.example",
                    "easyssf.transmitter.receivers.one.introspection.uri=https://login.acme.example/introspect",
                    "easyssf.transmitter.receivers.one.introspection.client-id=transmitter",
                    "easyssf.transmitter.receivers.one.introspection.client-secret=s3cret",
                    "easyssf.transmitter.receivers.two.issuer-uri=https://login.acme.example",
                    "easyssf.transmitter.receivers.two.introspection.uri=https://login.acme.example/introspect",
                    "easyssf.transmitter.receivers.two.introspection.client-id=transmitter",
                    "easyssf.transmitter.receivers.two.introspection.client-secret=another")
            .run((context) -> {
                assertThat(context).hasFailed();
                // and does not show a secret
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.transmitter.receivers.two.introspection")
                    .message()
                    .doesNotContain("s3cret");
            });
    }

    @Test
    void refusesAClientRegistrationThatCannotCallTheIntrospectionEndpoint() {
        String introspection = "easyssf.transmitter.receivers.acme.introspection.";
        // none of that name
        assertIntrospectionRefused(introspection + "client-registration", "https://login.globex.example",
                introspection + "client-registration=missing");
        // a client of another authorization server
        assertIntrospectionRefused(introspection + "client-registration", "https://login.acme.example",
                introspection + "client-registration=globex-introspection");
        // one that authenticates in a way that is not known here
        assertIntrospectionRefused(introspection + "client-registration", "https://login.globex.example",
                introspection + "client-registration=globex-key");
        // a secret that is no key for an assertion
        assertIntrospectionRefused(introspection + "client-registration", "https://login.globex.example",
                introspection + "client-registration=globex-short");
        // a client that is named twice
        assertIntrospectionRefused(introspection + "client-registration", "https://login.globex.example",
                introspection + "client-registration=globex-introspection", introspection + "client-id=transmitter");
        // no endpoint in the metadata of its provider, and none set
        assertIntrospectionRefused(introspection + "uri", "https://login.globex.example",
                introspection + "client-registration=globex");
    }

    private void assertIntrospectionRefused(String property, String issuer, String... properties) {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.issuer-uri=" + issuer)
            .withPropertyValues(properties)
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining(property)
                    .message()
                    .doesNotContain("introspection-secret");
            });
    }

    /**
     * The keys of an issuer are found through its metadata by the library, so that plain
     * http is called where the transmitter is told it may and nowhere else, also not
     * where the metadata points to.
     */
    @Test
    void metadataOfAnIssuerIsReadWhereTheTransmitterMayCallOnly() {
        List<String> asked = new ArrayList<>();
        Map<String, String> metadata = new LinkedHashMap<>();
        SsfHttpClient authorizationServer = (request) -> {
            asked.add(request.uri().toString());
            String body = metadata.get(request.uri().toString());
            return (body != null) ? new SsfHttpResponse(200, Map.of("Content-Type", List.of("application/json")), body)
                    : new SsfHttpResponse(404, Map.of(), "");
        };
        assertThatIllegalArgumentException().isThrownBy(() -> SsfTransmitterOAuth2AutoConfiguration
            .verifier("http://login.acme.example", null, authorizationServer, SsfOAuth2Settings.DEFAULTS));
        assertThat(asked).isEmpty();

        String issuer = "https://login.acme.example";
        metadata.put(issuer + "/.well-known/openid-configuration",
                "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"http://169.254.169.254/keys\"}");
        assertThatIllegalStateException()
            .isThrownBy(() -> SsfTransmitterOAuth2AutoConfiguration.verifier(issuer, null, authorizationServer,
                    SsfOAuth2Settings.DEFAULTS))
            .withMessageContaining("jwks_uri");

        metadata.put(issuer + "/.well-known/openid-configuration",
                "{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + issuer + "/keys\"}");
        assertThat(SsfTransmitterOAuth2AutoConfiguration.verifier(issuer, null, authorizationServer,
                SsfOAuth2Settings.DEFAULTS))
            .isNotNull();
        assertThat(asked).containsOnly(issuer + "/.well-known/openid-configuration");
    }

    /**
     * The metadata of an issuer is read with its first token. That it may not be read at
     * all, as it is at plain http, is said when the application starts, as it is of a
     * jwk-set-uri.
     */
    @Test
    void refusesAnIssuerWhoseMetadataIsNotAtHttpsUnlessItIsAllowed() {
        ApplicationContextRunner runner = this.clientOfOtherIssuers.withPropertyValues(
                "easyssf.transmitter.issuer=" + ISSUER,
                "easyssf.transmitter.receivers.acme.issuer-uri=http://login.acme.example/realm");
        runner.run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                .hasMessageContaining("easyssf.transmitter.receivers.acme.issuer-uri")
                .hasMessageContaining("easyssf.transmitter.oauth2.insecure-urls");
        });
        runner.withPropertyValues("easyssf.transmitter.oauth2.insecure-urls=http://login.acme.example/*")
            .run((context) -> assertThat(context).hasNotFailed());
    }

    /**
     * An issuer that is no URL of an authorization server, with one slash for instance,
     * is said to be that: the settings for development and for a missing issuer would
     * send the reader the wrong way.
     */
    @Test
    void refusesAnIssuerThatIsNoUrlOfAnAuthorizationServerAndSaysWhatItLacks() {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.issuer-uri=https:/login.acme.example/realm")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.transmitter.receivers.acme.issuer-uri")
                    .hasMessageContaining("needs a host")
                    .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("insecure-urls")
                        .doesNotContain("set it, or"));
            });
    }

    /**
     * The same where the issuer is the one of the client registration of the receiver:
     * the receiver has no issuer-uri of its own then, and is not told to set one.
     */
    @Test
    void refusesAnIssuerOfAClientRegistrationThatIsNoUrlOfAnAuthorizationServer() {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.client-registration=initech")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("https:/login.initech.example/realm")
                    .hasMessageContaining("needs a host")
                    .hasMessageContaining("client registration initech")
                    .satisfies((ex) -> assertThat(ex.getMessage()).doesNotContain("insecure-urls")
                        .doesNotContain("set it, or"));
            });
    }

    /**
     * And where the metadata of the issuer of a client registration may not be called:
     * the issuer that was refused is named, and where it is from.
     */
    @Test
    void refusesAnIssuerOfAClientRegistrationWhoseMetadataIsNotAtHttpsAndNamesIt() {
        ApplicationContextRunner runner = this.clientOfOtherIssuers.withPropertyValues(
                "easyssf.transmitter.issuer=" + ISSUER,
                "easyssf.transmitter.receivers.acme.client-registration=umbrella");
        runner.run((context) -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                .hasMessageContaining("http://login.umbrella.example/realm")
                .hasMessageContaining("easyssf.transmitter.oauth2.insecure-urls")
                .hasMessageContaining("client registration umbrella");
        });
        runner.withPropertyValues("easyssf.transmitter.oauth2.insecure-urls=http://login.umbrella.example/*")
            .run((context) -> assertThat(context).hasNotFailed());
    }

    @Test
    void introspectionEndpointIsCalledAsAClientRegistrationOfTheApplication() {
        List<SsfHttpRequest> requests = new ArrayList<>();
        SsfHttpClient authorizationServer = (request) -> {
            requests.add(request);
            return new SsfHttpResponse(200, Map.of(), "{\"active\":true,\"client_id\":\"acme\",\"sub\":\"acme\","
                    + "\"scope\":\"ssf.manage\",\"aud\":\"" + ISSUER + "\"}");
        };
        this.clientOfOtherIssuers.withBean(SsfHttpClient.class, () -> authorizationServer)
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.issuer-uri=https://login.globex.example",
                    "easyssf.transmitter.receivers.acme.introspection.client-registration=globex-introspection")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                SsfReceiverAuthenticator authenticator = context.getBean(SsfReceiverAuthenticator.class);
                assertThat(authenticator.authenticate(ISSUER, "Bearer opaque").receiver()).isEqualTo("acme");
                SsfHttpRequest request = requests.getFirst();
                // the endpoint of the metadata of the provider, and the way of the client
                assertThat(request.uri()).hasToString("https://login.globex.example/introspect");
                assertThat(request.body()).contains("client_id=transmitter&client_secret=introspection-secret");
                assertThat(request.headers()).doesNotContainKey("Authorization");
            });
    }

    @Test
    void clientAssertionIsForTheIssuerUnlessTheAuthorizationServerExpectsAnotherAudience() {
        List<SsfHttpRequest> requests = new ArrayList<>();
        SsfHttpClient authorizationServer = (request) -> {
            requests.add(request);
            return new SsfHttpResponse(200, Map.of(), "{\"active\":false}");
        };
        ApplicationContextRunner introspecting = this.clientOfOtherIssuers
            .withBean(SsfHttpClient.class, () -> authorizationServer)
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.issuer-uri=https://login.globex.example",
                    "easyssf.transmitter.receivers.acme.introspection.client-registration=globex-assertion");
        introspecting.run((context) -> {
            context.getBean(SsfReceiverAuthenticator.class).authenticate(ISSUER, "Bearer opaque");
            assertThat(assertionAudience(requests.getLast())).containsExactly("https://login.globex.example");
        });
        introspecting
            .withPropertyValues("easyssf.transmitter.receivers.acme.introspection.client-assertion-audience="
                    + "https://login.globex.example/token")
            .run((context) -> {
                context.getBean(SsfReceiverAuthenticator.class).authenticate(ISSUER, "Bearer opaque");
                assertThat(assertionAudience(requests.getLast())).containsExactly("https://login.globex.example/token");
            });
    }

    private static List<String> assertionAudience(SsfHttpRequest request) throws Exception {
        String assertion = request.body().substring(request.body().indexOf("client_assertion=") + 17);
        return SignedJWT.parse(assertion).getJWTClaimsSet().getAudience();
    }

    @Test
    void refusesToIntrospectAtMoreThanOneAuthorizationServer() {
        // an opaque token of the one would be shown to the other
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.issuer-uri=https://login.acme.example",
                    "easyssf.transmitter.receivers.acme.introspection.uri=https://login.acme.example/introspect",
                    "easyssf.transmitter.receivers.acme.introspection.client-id=transmitter",
                    "easyssf.transmitter.receivers.acme.introspection.client-secret=s3cret",
                    "easyssf.transmitter.receivers.initech.issuer-uri=https://login.initech.example",
                    "easyssf.transmitter.receivers.initech.introspection.uri=https://login.initech.example/introspect",
                    "easyssf.transmitter.receivers.initech.introspection.client-id=transmitter",
                    "easyssf.transmitter.receivers.initech.introspection.client-secret=s3cret")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("https://login.acme.example")
                    .hasMessageContaining("https://login.initech.example")
                    .message()
                    .doesNotContain("s3cret");
            });
    }

    @Test
    void opaqueTokensOfAnotherAuthorizationServerAreIntrospected() {
        List<SsfHttpRequest> requests = new ArrayList<>();
        SsfHttpClient authorizationServer = (request) -> {
            requests.add(request);
            boolean known = request.body().startsWith("token=opaque-of-two&");
            return new SsfHttpResponse(200, Map.of(),
                    known ? "{\"active\":true,\"client_id\":\"two\",\"sub\":\"two\",\"scope\":\"ssf.read\",\"aud\":\""
                            + ISSUER + "\"}" : "{\"active\":false}");
        };
        this.clientOfOtherIssuers.withBean(SsfHttpClient.class, () -> authorizationServer)
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.one.issuer-uri=https://login.acme.example",
                    "easyssf.transmitter.receivers.one.introspection.uri=https://login.acme.example/introspect",
                    "easyssf.transmitter.receivers.one.introspection.client-id=transmitter",
                    "easyssf.transmitter.receivers.one.introspection.client-secret=s3cret",
                    // of the same authorization server, so asked about in the same way
                    "easyssf.transmitter.receivers.two.issuer-uri=https://login.acme.example",
                    // another one, whose tokens are JWTs that are verified
                    "easyssf.transmitter.receivers.globex.client-registration=globex",
                    "easyssf.transmitter.receivers.fixed.access-token=secret")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                SsfReceiverAuthenticator authenticator = context.getBean(SsfReceiverAuthenticator.class);
                assertThat(authenticator.authenticate(ISSUER, "Bearer unknown").refused()).isTrue();
                SsfReceiverAuthenticator.Result two = authenticator.authenticate(ISSUER, "Bearer opaque-of-two");
                assertThat(two.receiver()).isEqualTo("two");
                assertThat(two.access()).isEqualTo(SsfReceiverAccess.READ);
                assertThat(requests).hasSize(2)
                    .allSatisfy((request) -> assertThat(request.uri())
                        .hasToString("https://login.acme.example/introspect"));
                // a fixed token is known before anybody is asked
                assertThat(authenticator.authenticate(ISSUER, "Bearer secret").receiver()).isEqualTo("fixed");
                assertThat(requests).hasSize(2);
            });
    }

    @Test
    void refusesAReceiverWithATokenAndAnIssuer() {
        this.clientOfOtherIssuers
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.receivers.acme.access-token=secret",
                    "easyssf.transmitter.receivers.acme.issuer-uri=https://login.acme.example")
            .run((context) -> {
                assertThat(context).hasFailed();
                // and does not show the token
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.transmitter.receivers.acme.access-token")
                    .message()
                    .doesNotContain("'secret'");
            });
    }

    @Test
    void refusesAnEventAliasThatRedefinesOne() {
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.event-aliases.CaepSessionRevoked=https://events.example/other")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.event-aliases.CaepSessionRevoked");
            });
    }

    @Test
    void eventFamiliesOfTheApplicationAreRegistered() {
        String namespace = "https://events.acme.example/transmitter-family/";
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.event-families.acme-transmitter=" + namespace)
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(SsfEventFamily.named("acme-transmitter")).isSameAs(SsfEventFamily.of(namespace + "moved"))
                    .isNotNull();
            });
    }

    /**
     * A family with its event types: each gets an alias, and the name of the family
     * stands for all of them where event types are listed.
     */
    @Test
    void eventTypesOfAFamilyAreSupportedByTheNameOfTheFamily() {
        String namespace = "https://events.acme.example/transmitter-fleet/";
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.event-families.acme-fleet.namespace=" + namespace,
                    "easyssf.event-families.acme-fleet.event-types=vehicle-parked,vehicle-moved",
                    "easyssf.transmitter.events-supported=acme-fleet,CaepSessionRevoked",
                    "easyssf.transmitter.receivers.acme.access-token=secret",
                    "easyssf.transmitter.receivers.acme.events=acme-fleet")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                assertThat(SsfEventTypes.resolve("AcmeFleetVehicleParked")).isEqualTo(namespace + "vehicle-parked");
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                assertThat(transmitter.getSettings().eventsSupported()).containsExactly(namespace + "vehicle-moved",
                        namespace + "vehicle-parked", SsfEventTypes.CAEP_SESSION_REVOKED);
                assertThat(transmitter.receiverRegistration("acme").orElseThrow().events())
                    .hasValue(List.of(namespace + "vehicle-moved", namespace + "vehicle-parked"));
            });
    }

    @Test
    void refusesAnEventTypeOfAFamilyWhoseAliasIsTaken() {
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                // its event type "revoked" would be CaepSessionRevoked, which CAEP has
                "easyssf.event-families.caep-session.namespace=urn:acme:caep-session:",
                "easyssf.event-families.caep-session.event-types=revoked")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.event-families.caep-session")
                    .hasMessageContaining("CaepSessionRevoked");
            });
    }

    @Test
    void refusesAnEventFamilyWithTheNamespaceOfASpecification() {
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.event-families.mine=https://schemas.openid.net/secevent/risc/event-type/")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("easyssf.event-families.mine");
            });
    }

    @Test
    void eventTypesOfTheApplicationAreNamedByTheirAliases() {
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.event-aliases.AcmeDoorOpened=https://events.acme.example/door-opened",
                    "easyssf.transmitter.events-supported=CaepSessionRevoked,AcmeDoorOpened",
                    "easyssf.transmitter.receivers.fixed.access-token=secret",
                    "easyssf.transmitter.receivers.fixed.events=AcmeDoorOpened")
            .run((context) -> {
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                assertThat(transmitter.getSettings().eventsSupported()).containsExactly(
                        SsfEventTypes.resolve("CaepSessionRevoked"), "https://events.acme.example/door-opened");
                assertThat(transmitter.receiverRegistration("fixed").orElseThrow().events())
                    .hasValue(List.of("https://events.acme.example/door-opened"));
            });
    }

    @Test
    void clientsOfOtherAuthorizationServersAreReceivers() {
        this.clientOfOtherIssuers.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                // named by issuer and client
                "easyssf.transmitter.receivers.acme.issuer-uri=https://login.acme.example",
                "easyssf.transmitter.receivers.acme.jwk-set-uri=https://login.acme.example/keys",
                "easyssf.transmitter.receivers.acme.client-id=acme-ssf",
                "easyssf.transmitter.receivers.acme.events=CaepSessionRevoked",
                // named by a client registration of the application
                "easyssf.transmitter.receivers.globex.client-registration=globex",
                "easyssf.transmitter.receivers.fixed.access-token=secret")
            .run((context) -> {
                assertThat(context).hasNotFailed();
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                SsfReceiverRegistration acme = transmitter.receiverRegistration("acme").orElseThrow();
                assertThat(acme.events()).hasValue(List.of(SsfEventTypes.resolve("CaepSessionRevoked")));
                // not found by its client identifier, which is unique at its issuer only
                assertThat(acme.clientId()).isEmpty();
                assertThat(context.getBeansOfType(SsfReceiverAuthenticatorContribution.class)).hasSize(1);
                SsfReceiverAuthenticator authenticator = context.getBean(SsfReceiverAuthenticator.class);
                // no token of theirs here, but the others still work and nothing else
                // does
                assertThat(authenticator.authenticate(ISSUER, "Bearer secret").receiver()).isEqualTo("fixed");
                assertThat(authenticator.authenticate(ISSUER, "Bearer not-a-jwt").refused()).isTrue();
            });
    }

    @Test
    void refusesASigningKeyThatIsNoJwk(@TempDir Path directory) throws Exception {
        Path key = Files.writeString(directory.resolve("key.json"), "-----BEGIN PRIVATE KEY-----");
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.signing.jwk-location=file:" + key)
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .isInstanceOf(InvalidConfigurationPropertyValueException.class)
                    .hasMessageContaining("easyssf.transmitter.signing.jwk-location");
            });
    }

    @Test
    void authenticatesNobodyWithoutReceivers() {
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER).run((context) -> {
            SsfReceiverAuthenticator authenticator = context.getBean(SsfReceiverAuthenticator.class);
            assertThat(authenticator.authenticate(ISSUER, null).isAuthenticated()).isFalse();
            assertThat(authenticator.authenticate(ISSUER, "Bearer anything").refused()).isTrue();
        });
    }

    @Test
    void receiversOfThePropertiesAreNobodysWhereTheApplicationHasSeveralTransmitters() {
        this.runner.withUserConfiguration(Tenants.class)
            .withPropertyValues("easyssf.transmitter.receivers.acme.access-token=secret")
            .run((context) -> {
                SsfReceiverAuthenticator authenticator = context.getBean(SsfReceiverAuthenticator.class);
                assertThat(authenticator.authenticate("https://idp.example/tenants/one", "Bearer secret").refused())
                    .isTrue();
                assertThat(authenticator.authenticate("https://idp.example/tenants/two", "Bearer secret").refused())
                    .isTrue();
            });
    }

    @Test
    void hasNoTransmitterWithoutIssuer() {
        this.runner.run((context) -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(SsfTransmitter.class);
            assertThat(context).doesNotHaveBean(SsfSetSigner.class);
            // transmitters may be registered while the application runs
            assertThat(context).hasSingleBean(SsfTransmitters.class);
            assertThat(context).hasSingleBean(SsfTransmitterEndpoints.class);
        });
    }

    @Test
    void isSwitchedOff() {
        this.runner.withPropertyValues("easyssf.transmitter.enabled=false", "easyssf.transmitter.issuer=" + ISSUER)
            .run((context) -> {
                assertThat(context).doesNotHaveBean(SsfTransmitter.class);
                assertThat(context).doesNotHaveBean(SsfTransmitterEndpoints.class);
            });
    }

    @Test
    void buildsTheTransmitterOfTheProperties() {
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                "easyssf.transmitter.events-supported=CaepSessionRevoked,CaepCredentialChange",
                "easyssf.transmitter.delivery-methods=poll", "easyssf.transmitter.default-subjects=none",
                "easyssf.transmitter.authorization-schemes=urn:ietf:rfc:6749", "easyssf.transmitter.max-poll-events=7",
                "easyssf.transmitter.max-set-size=128KB", "easyssf.transmitter.verify-stream-after-creation=true",
                "easyssf.transmitter.verify-stream-after-creation-delay=250ms",
                "easyssf.transmitter.receivers.other.verify-stream-after-creation=false",
                "easyssf.transmitter.receivers.other.default-stream-status=paused",
                "easyssf.transmitter.receivers.other.inactivity-timeout=30m",
                "easyssf.transmitter.receivers.other.verification-regardless-of-status=false",
                "easyssf.transmitter.receivers.other.trace-propagation=true",
                "easyssf.transmitter.receivers.acme.access-token=secret",
                "easyssf.transmitter.receivers.acme.audience=https://acme.example",
                "easyssf.transmitter.receivers.other.access-token=other-secret")
            .run((context) -> {
                SsfTransmitterSettings settings = context.getBean(SsfTransmitter.class).getSettings();
                assertThat(settings.issuer()).isEqualTo(ISSUER);
                assertThat(settings.eventsSupported()).containsExactly(SsfEventTypes.resolve("CaepSessionRevoked"),
                        SsfEventTypes.resolve("CaepCredentialChange"));
                assertThat(settings.deliveryMethods()).containsExactly(SsfDeliveryMethod.POLL);
                assertThat(settings.deliversRegisteredSubjectsOnly()).isTrue();
                assertThat(settings.authorizationSchemes()).containsExactly("urn:ietf:rfc:6749");
                assertThat(settings.maxPollEvents()).isEqualTo(7);
                assertThat(settings.maxSetSize()).isEqualTo(128 * 1024);
                assertThat(settings.verifyStreamAfterCreation()).isTrue();
                assertThat(settings.verifyStreamAfterCreationDelay()).isEqualTo(java.time.Duration.ofMillis(250));
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                assertThat(transmitter.receiverRegistration("acme").orElseThrow().audience())
                    .containsExactly("https://acme.example");
                assertThat(transmitter.receiverRegistration("acme").orElseThrow().clientId()).isEmpty();
                assertThat(transmitter.receiverRegistration("other").orElseThrow().audience()).isEmpty();
                assertThat(transmitter.receiverRegistration("other").orElseThrow().verifyStreamAfterCreation())
                    .contains(false);
                assertThat(transmitter.receiverRegistration("acme").orElseThrow().verifyStreamAfterCreation())
                    .isEmpty();
                assertThat(transmitter.receiverRegistration("other").orElseThrow().defaultStreamStatus())
                    .contains(org.easyssf.core.stream.SsfStreamState.PAUSED);
                assertThat(transmitter.receiverRegistration("acme").orElseThrow().defaultStreamStatus()).isEmpty();
                assertThat(transmitter.receiverRegistration("other").orElseThrow().inactivityTimeout())
                    .contains(java.time.Duration.ofMinutes(30));
                assertThat(transmitter.receiverRegistration("acme").orElseThrow().inactivityTimeout()).isEmpty();
                assertThat(transmitter.receiverRegistration("other").orElseThrow().verificationRegardlessOfStatus())
                    .contains(false);
                assertThat(transmitter.receiverRegistration("acme").orElseThrow().verificationRegardlessOfStatus())
                    .isEmpty();
                assertThat(transmitter.receiverRegistration("other").orElseThrow().tracePropagation()).contains(true);
                assertThat(transmitter.receiverRegistration("acme").orElseThrow().tracePropagation()).isEmpty();
                assertThat(settings.audience("other")).containsExactly("other");

                SsfReceiverAuthenticator authenticator = context.getBean(SsfReceiverAuthenticator.class);
                assertThat(authenticator.authenticate(ISSUER, "Bearer secret").receiver()).isEqualTo("acme");
                assertThat(authenticator.authenticate(ISSUER, "Bearer other-secret").receiver()).isEqualTo("other");
                assertThat(authenticator.authenticate(ISSUER, "Bearer wrong").refused()).isTrue();
                // the receivers of the properties are the ones of this transmitter
                assertThat(authenticator.authenticate("https://idp.example/tenants/other", "Bearer secret").refused())
                    .isTrue();

                assertThat(context.getBean(SsfTransmitters.class).resolve(ISSUER))
                    .containsSame(context.getBean(SsfTransmitter.class));
            });
    }

    @Test
    void signsWithTheConfiguredKey(@TempDir Path directory) throws Exception {
        ECKey key = new ECKeyGenerator(Curve.P_256).keyID("transmitter-key").generate();
        Path file = Files.writeString(directory.resolve("key.json"), key.toJSONString());
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.signing.jwk-location=file:" + file)
            .run((context) -> {
                String jwkSet = context.getBean(SsfTransmitter.class).jwkSet().toString();
                assertThat(jwkSet).contains("transmitter-key").doesNotContain(key.getD().toString());
            });
    }

    @Test
    void backsOffForThePartsOfTheApplication() {
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER)
            .withUserConfiguration(OwnParts.class)
            .run((context) -> {
                assertThat(context).hasSingleBean(SsfStreamStore.class);
                assertThat(context).hasSingleBean(SsfSetSigner.class);
                assertThat(context.getBean(SsfTransmitter.class).jwkSet())
                    .isEqualTo(context.getBean(SsfSetSigner.class).jwkSet());
                assertThat(OwnParts.customized.get()).isNotNull();
            });
    }

    @Test
    void pushesToPublicAddressesOnlyWhereThatIsAsked() {
        SsfStreamRequest inside = SsfStreamRequest.push(URI.create("https://127.0.0.1/ssf/push"), null,
                List.of("CaepSessionRevoked"), null);
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.public-push-endpoints-only=true")
            .run((context) -> {
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                assertThatExceptionOfType(SsfTransmitterException.class)
                    .isThrownBy(() -> transmitter.streamManagementService().createStream("acme", inside))
                    .withMessageContaining("must not lead into a private network");
                // the rules of the library hold as before
                assertThatExceptionOfType(SsfTransmitterException.class)
                    .isThrownBy(() -> transmitter.streamManagementService()
                        .createStream("acme",
                                SsfStreamRequest.push(URI.create("http://93.184.216.34/ssf/push"), null,
                                        List.of("CaepSessionRevoked"), null)))
                    .withMessageContaining("must be an https URL");
                assertThat(transmitter.streamManagementService()
                    .createStream("acme", SsfStreamRequest.push(URI.create("https://93.184.216.34/ssf/push"), null,
                            List.of("CaepSessionRevoked"), null)))
                    .isNotNull();
            });
        // not by default: a transmitter may push to receivers next to it
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER).run((context) -> {
            assertThat(context.getBean(SsfTransmitter.class).streamManagementService().createStream("acme", inside))
                .isNotNull();
        });
    }

    @Test
    void propertyAddsToThePushEndpointPolicyOfTheApplication() {
        this.runner
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER,
                    "easyssf.transmitter.public-push-endpoints-only=true")
            .withBean(SsfPushEndpointPolicy.class,
                    () -> (endpointUrl, policyContext) -> endpointUrl.getPath().startsWith("/ssf/") ? Optional.empty()
                            : Optional.of("not a path of ours"))
            .run((context) -> {
                SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
                assertThatExceptionOfType(SsfTransmitterException.class)
                    .isThrownBy(() -> transmitter.streamManagementService()
                        .createStream("acme",
                                SsfStreamRequest.push(URI.create("https://93.184.216.34/other"), null,
                                        List.of("CaepSessionRevoked"), null)))
                    .withMessageContaining("not a path of ours");
                assertThatExceptionOfType(SsfTransmitterException.class)
                    .isThrownBy(() -> transmitter.streamManagementService()
                        .createStream("acme",
                                SsfStreamRequest.push(URI.create("https://10.0.0.1/ssf/push"), null,
                                        List.of("CaepSessionRevoked"), null)))
                    .withMessageContaining("must not lead into a private network");
            });
    }

    @Test
    void authorizerOfTheApplicationIsSetOnEveryPusherThatHasNoneOfItsOwn() {
        SsfPushAuthorizer ofTheApplication = (request, context, client) -> client.execute(request);
        SsfPushAuthorizer ofThePusher = (request, context, client) -> client.execute(request);
        // without one, the pusher of the starter sends the header of the stream
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER).run((context) -> {
            assertThat(((SsfHttpSetPusher) context.getBean(SsfSetPusher.class)).getAuthorizer())
                .isSameAs(SsfPushAuthorizer.header());
        });
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER)
            .withBean(SsfPushAuthorizer.class, () -> ofTheApplication)
            .run((context) -> {
                assertThat(((SsfHttpSetPusher) context.getBean(SsfSetPusher.class)).getAuthorizer())
                    .isSameAs(ofTheApplication);
            });
        // a pusher of the application, with a client of its own
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER)
            .withBean(SsfPushAuthorizer.class, () -> ofTheApplication)
            .withBean(SsfSetPusher.class, () -> new SsfHttpSetPusher((request) -> {
                throw new IOException("nobody there");
            }))
            .run((context) -> {
                assertThat(context).hasSingleBean(SsfSetPusher.class);
                assertThat(((SsfHttpSetPusher) context.getBean(SsfSetPusher.class)).getAuthorizer())
                    .isSameAs(ofTheApplication);
            });
        // one that was given an authorizer keeps it
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER)
            .withBean(SsfPushAuthorizer.class, () -> ofTheApplication)
            .withBean(SsfSetPusher.class, () -> {
                JdkSsfSetPusher pusher = new JdkSsfSetPusher();
                pusher.setAuthorizer(ofThePusher);
                return pusher;
            })
            .run((context) -> {
                assertThat(((SsfHttpSetPusher) context.getBean(SsfSetPusher.class)).getAuthorizer())
                    .isSameAs(ofThePusher);
            });
    }

    @Test
    void transmitterIsObservedWhereTheApplicationHasAnObservationRegistry() {
        List<String> observed = new CopyOnWriteArrayList<>();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new ObservationHandler<>() {

            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                observed.add(context.getName());
            }

        });
        ApplicationContextRunner observing = this.runner
            .withConfiguration(AutoConfigurations.of(SsfTransmitterObservationAutoConfiguration.class))
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER);
        // no registry, nothing to observe with
        observing.run((context) -> assertThat(context).doesNotHaveBean(SsfTransmitterObservations.class));
        observing.withBean(ObservationRegistry.class, () -> registry)
            .withPropertyValues("easyssf.transmitter.observations.enabled=false")
            .run((context) -> assertThat(context).doesNotHaveBean(SsfTransmitterObservations.class));

        observing.withBean(ObservationRegistry.class, () -> registry).run((context) -> {
            assertThat(context).hasSingleBean(MicrometerSsfTransmitterObservations.class);
            SsfTransmitter transmitter = context.getBean(SsfTransmitter.class);
            transmitter.streamManagementService()
                .createStream("acme", SsfStreamRequest.poll(List.of("CaepSessionRevoked"), null));
            transmitter.publish(SsfCaepEvent.of("CaepSessionRevoked", null),
                    SsfSubject.from(SsfSubjectIdentifiers.email("user@example.com")));
            assertThat(observed).containsExactly(MicrometerSsfTransmitterObservations.ENQUEUE,
                    MicrometerSsfTransmitterObservations.PUBLISH);
        });
        // the application's own takes its place
        observing.withBean(ObservationRegistry.class, () -> registry)
            .withBean(SsfTransmitterObservations.class, () -> SsfTransmitterObservations.NOOP)
            .run((context) -> assertThat(context).doesNotHaveBean(MicrometerSsfTransmitterObservations.class));
    }

    @Test
    void buildsTheTransmitterOfTheSettingsOfTheApplication() {
        this.runner.withUserConfiguration(OwnSettings.class).run((context) -> {
            assertThat(context.getBean(SsfTransmitter.class).getIssuer()).isEqualTo("https://own.example");
        });
    }

    @Test
    void findsEveryTransmitterOfTheApplication() {
        this.runner.withUserConfiguration(Tenants.class).run((context) -> {
            assertThat(context.getBeansOfType(SsfTransmitter.class)).hasSize(2);
            SsfTransmitters transmitters = context.getBean(SsfTransmitters.class);
            assertThat(transmitters.resolve("https://idp.example/tenants/one")).isPresent();
            assertThat(transmitters.resolve("https://idp.example/tenants/two")).isPresent();
            assertThat(transmitters.resolve("https://idp.example/tenants/three")).isEmpty();
        });
    }

    @Test
    void servesTheEndpointsInAServletApplicationOnly() {
        this.runner.withPropertyValues("easyssf.transmitter.issuer=" + ISSUER)
            .run((context) -> assertThat(context).doesNotHaveBean(SsfTransmitterMvcEndpoints.class));
        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SsfTransmitterAutoConfiguration.class,
                    SsfTransmitterEndpointsAutoConfiguration.class))
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER)
            .run((context) -> {
                assertThat(context).hasSingleBean(SsfTransmitterMvcEndpoints.class);
                assertThat(context.getBean(SsfTransmitterEndpoints.class)
                    .handles(URI.create("https://idp.example/tenants/acme/streams"))).isTrue();
            });
        new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SsfTransmitterAutoConfiguration.class,
                    SsfTransmitterEndpointsAutoConfiguration.class))
            .withPropertyValues("easyssf.transmitter.issuer=" + ISSUER, "easyssf.transmitter.endpoints.enabled=false")
            .run((context) -> assertThat(context).doesNotHaveBean(SsfTransmitterMvcEndpoints.class));
    }

    private static void issue(OAuth2AuthorizationService authorizations, RegisteredClient client, String value) {
        Instant now = Instant.now();
        authorizations.save(OAuth2Authorization.withRegisteredClient(client)
            .id("authorization-" + value)
            .principalName(client.getClientId())
            .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
            .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, value, now, now.plusSeconds(60),
                    Set.of("ssf.manage")))
            .build());
    }

    /**
     * What makes an application an authorization server for the starter: its clients, and
     * here the tokens it issued as well.
     */
    @Configuration(proxyBeanMethods = false)
    static class AuthorizationServer {

        @Bean
        RegisteredClientRepository clients() {
            return new InMemoryRegisteredClientRepository(client("client-1"), client("client-2"), client("client-3"));
        }

        @Bean
        OAuth2AuthorizationService authorizations() {
            return new InMemoryOAuth2AuthorizationService();
        }

        @Bean
        SsfSetSigner signer() {
            return NimbusSsfSetSigner.generate();
        }

        private static RegisteredClient client(String clientId) {
            return RegisteredClient.withId("id-of-" + clientId)
                .clientId(clientId)
                .clientSecret("{noop}secret-of-" + clientId)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("ssf.manage")
                .scope("ssf.read")
                .build();
        }

    }

    /**
     * An application that is a client of another authorization server, as one with
     * {@code spring.security.oauth2.client.*} is.
     */
    @Configuration(proxyBeanMethods = false)
    static class OAuth2Client {

        @Bean
        ClientRegistrationRepository clientRegistrations() {
            return new InMemoryClientRegistrationRepository(
                    ClientRegistration.withRegistrationId("globex")
                        .clientId("globex-ssf")
                        .clientSecret("secret")
                        .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                        .tokenUri("https://login.globex.example/token")
                        .issuerUri("https://login.globex.example")
                        .jwkSetUri("https://login.globex.example/keys")
                        .build(),
                    // a provider whose issuer is no URL of an authorization server
                    ClientRegistration.withRegistrationId("initech")
                        .clientId("initech-ssf")
                        .clientSecret("secret")
                        .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                        .tokenUri("https://login.initech.example/token")
                        .issuerUri("https:/login.initech.example/realm")
                        .build(),
                    // a provider whose metadata is not at https
                    ClientRegistration.withRegistrationId("umbrella")
                        .clientId("umbrella-ssf")
                        .clientSecret("secret")
                        .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                        .tokenUri("http://login.umbrella.example/token")
                        .issuerUri("http://login.umbrella.example/realm")
                        .build(),
                    // what the transmitter is at that authorization server
                    transmitterAt("globex-introspection", ClientAuthenticationMethod.CLIENT_SECRET_POST,
                            "introspection-secret"),
                    transmitterAt("globex-key", ClientAuthenticationMethod.PRIVATE_KEY_JWT, "introspection-secret"),
                    transmitterAt("globex-short", ClientAuthenticationMethod.CLIENT_SECRET_JWT, "introspection-secret"),
                    transmitterAt("globex-assertion", ClientAuthenticationMethod.CLIENT_SECRET_JWT,
                            "an-introspection-secret-of-thirty-two-bytes"));
        }

        private static ClientRegistration transmitterAt(String registrationId, ClientAuthenticationMethod method,
                String secret) {
            return ClientRegistration.withRegistrationId(registrationId)
                .clientId("transmitter")
                .clientSecret(secret)
                .clientAuthenticationMethod(method)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri("https://login.globex.example/token")
                .issuerUri("https://login.globex.example")
                .providerConfigurationMetadata(
                        Map.of("introspection_endpoint", "https://login.globex.example/introspect"))
                .build();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class OwnParts {

        static final AtomicReference<SsfTransmitter.Builder> customized = new AtomicReference<>();

        @Bean
        SsfStreamStore ownStreamStore() {
            return new InMemorySsfStreamStore();
        }

        @Bean
        SsfSetSigner ownSigner() {
            return NimbusSsfSetSigner.generate();
        }

        @Bean
        SsfTransmitterCustomizer customizer() {
            return customized::set;
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class OwnRegistrationStore {

        @Bean
        SsfReceiverRegistrationStore ownRegistrationStore() {
            return new InMemorySsfReceiverRegistrationStore();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class OwnEndpoints {

        @Bean
        SsfTransmitterEndpoints ownEndpoints(SsfTransmitterResolver transmitters,
                SsfReceiverAuthenticator authenticator) {
            return new SsfTransmitterEndpoints(transmitters, authenticator);
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class OwnSettings {

        @Bean
        SsfTransmitterSettings ownSettings() {
            return SsfTransmitterSettings.builder("https://own.example").build();
        }

        @Bean
        SsfSetSigner ownSigner() {
            return NimbusSsfSetSigner.generate();
        }

    }

    @Configuration(proxyBeanMethods = false)
    static class Tenants {

        @Bean
        SsfTransmitter one(SsfStreamStore streamStore) {
            return tenant("one", streamStore);
        }

        @Bean
        SsfTransmitter two(SsfStreamStore streamStore) {
            return tenant("two", streamStore);
        }

        private static SsfTransmitter tenant(String name, SsfStreamStore streamStore) {
            return SsfTransmitter
                .builder(SsfTransmitterSettings.builder("https://idp.example/tenants/" + name)
                    .eventsSupported(List.of("CaepSessionRevoked"))
                    .build(), NimbusSsfSetSigner.generate())
                .streamStore(streamStore)
                .build();
        }

    }

    @Test
    void malformedIssuerKeepsItsQueryOutOfThePropertyError() {
        this.runner.withPropertyValues("easyssf.transmitter.issuer=https://bad host.example/path?key=issuer-secret")
            .run((context) -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("easyssf.transmitter.issuer")
                    .message()
                    .doesNotContain("issuer-secret");
            });
    }

}
