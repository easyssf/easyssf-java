package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.util.ArrayList;
import java.util.List;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticatorContribution;
import org.easyssf.transmitter.auth.oauth2.HttpSsfTokenIntrospector.ClientAuthentication;
import org.easyssf.transmitter.auth.oauth2.SsfAccessTokenVerifier;
import org.easyssf.transmitter.auth.oauth2.SsfAuthorizationServerMetadata;
import org.easyssf.transmitter.auth.oauth2.SsfOAuth2Receivers;
import org.easyssf.transmitter.auth.oauth2.SsfOAuth2Settings;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverSettings;
import org.easyssf.transmitter.receiver.SsfReceiverSettingsException;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.easyssf.transmitter.spring.boot.oauth2.JwtDecoderSsfAccessTokenVerifier;
import org.easyssf.transmitter.spring.boot.oauth2.SpringSsfDpopProofVerifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtTypeValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.util.StringUtils;

/**
 * {@link AutoConfiguration Auto-configuration} for receivers that are clients of other
 * authorization servers than this application: a receiver under
 * {@code easyssf.transmitter.receivers.<name>} that names the issuer of its access tokens
 * ({@code issuer-uri}) and its client ({@code client-id}), or a Spring Security client
 * registration that stands for both ({@code client-registration}). The transmitter
 * verifies their access tokens as a resource server does, or asks the authorization
 * server about them where a receiver names its introspection endpoint
 * ({@code introspection.uri}, RFC 7662); what a token has to be like is at
 * {@code easyssf.transmitter.oauth2.*}.
 */
@AutoConfiguration(before = SsfTransmitterAutoConfiguration.class)
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass({ SsfTransmitter.class, JwtDecoder.class, NimbusJwtDecoder.class })
@ConditionalOnBooleanProperty(name = "easyssf.transmitter.enabled", matchIfMissing = true)
@EnableConfigurationProperties(SsfTransmitterProperties.class)
public final class SsfTransmitterOAuth2AutoConfiguration {

    private static final Log logger = LogFactory.getLog(SsfTransmitterOAuth2AutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(name = "ssfIssuerReceivers")
    SsfReceiverAuthenticatorContribution ssfIssuerReceivers(SsfTransmitterProperties properties,
            SsfReceiverRegistrationStore receiverRegistrations, ObjectProvider<ClientRegistrationLookup> registrations,
            ObjectProvider<SsfHttpClient> httpClient) {
        List<SsfReceiverSettings> receivers = new ArrayList<>();
        properties.getReceivers().forEach((name, receiver) -> {
            SsfTransmitterProperties.Introspection introspection = receiver.getIntrospection();
            String property = "easyssf.transmitter.receivers." + name + ".introspection";
            boolean introspected = StringUtils.hasText(introspection.getUri())
                    || StringUtils.hasText(introspection.getClientRegistration());
            if (!receiver.isClient() || !receiver.isClientOfAnotherIssuer()) {
                if (introspected) {
                    boolean byUri = StringUtils.hasText(introspection.getUri());
                    throw new InvalidConfigurationPropertyValueException(
                            property + (byUri ? ".uri" : ".client-registration"),
                            byUri ? SsfTransmitterAutoConfiguration.shown(introspection.getUri())
                                    : introspection.getClientRegistration(),
                            "Only the access tokens of another authorization server are introspected: name it with "
                                    + "issuer-uri or client-registration");
                }
                return;
            }
            // what a client registration of Spring Security says of the receiver, and of
            // the client the introspection endpoint is called as; the rest is decided by
            // the library
            Resolved resolved = resolve(name, receiver, registrations.getIfAvailable());
            receivers.add(
                    SsfTransmitterAutoConfiguration.receiverSettingsBuilder(name, receiver)
                        .authorizationServer(resolved.issuer())
                        .jwkSetUri(resolved.jwkSetUri())
                        .clientId(resolved.clientId())
                        .introspection(introspected ? introspection(property, introspection, resolved.issuer(),
                                registrations.getIfAvailable()) : null)
                        .build());
        });
        SsfTransmitterProperties.Oauth2 oauth2 = properties.getOauth2();
        SsfOAuth2Settings.Builder builder = SsfOAuth2Settings.builder();
        try {
            builder.insecureUrlPatterns(oauth2.getInsecureUrls());
        }
        catch (IllegalArgumentException ex) {
            throw new InvalidConfigurationPropertyValueException("easyssf.transmitter.oauth2.insecure-urls",
                    SsfTransmitterAutoConfiguration.shown(oauth2.getInsecureUrls()), ex.getMessage());
        }
        if (!oauth2.getInsecureUrls().isEmpty()) {
            logger.warn("The SSF transmitter calls authorization servers without TLS at "
                    + SsfTransmitterAutoConfiguration.shown(oauth2.getInsecureUrls())
                    + " (easyssf.transmitter.oauth2.insecure-urls), which is for development only");
        }
        SsfOAuth2Settings settings = builder.manageScope(oauth2.getManageScope())
            .readScope(oauth2.getReadScope())
            .clientCredentialsOnly(oauth2.isClientCredentialsOnly())
            .audiences(oauth2.getAudiences())
            .clientIdClaims(oauth2.getClientIdClaims())
            .clientTokenClaims(oauth2.getClientTokenClaims())
            .introspectionCacheDuration(oauth2.getIntrospectionCacheDuration())
            .build();
        List<SsfReceiverAuthenticator> authenticators;
        try {
            SsfHttpClient client = httpClient.getIfAvailable(JdkSsfHttpClient::new);
            authenticators = SsfOAuth2Receivers.authenticators(receivers, settings, receiverRegistrations,
                    (issuer, jwkSetUri) -> verifier(issuer, jwkSetUri, client, settings), client,
                    new SpringSsfDpopProofVerifier());
        }
        catch (SsfReceiverSettingsException ex) {
            throw SsfTransmitterAutoConfiguration.invalid(properties, ex);
        }
        SsfReceiverAuthenticator authenticator = (authenticators.size() == 1) ? authenticators.getFirst()
                : SsfReceiverAuthenticator.anyOf(authenticators);
        return () -> authenticator;
    }

    /**
     * The client the introspection endpoint is called as: the one that is named, or a
     * client registration of the application.
     */
    private static SsfReceiverSettings.Introspection introspection(String property,
            SsfTransmitterProperties.Introspection introspection, String issuer,
            ClientRegistrationLookup registrations) {
        String endpoint = introspection.getUri();
        String clientId = introspection.getClientId();
        String clientSecret = introspection.getClientSecret();
        ClientAuthentication authentication = ClientAuthentication.CLIENT_SECRET_BASIC;
        String registrationId = introspection.getClientRegistration();
        if (StringUtils.hasText(registrationId)) {
            if (StringUtils.hasText(clientId) || StringUtils.hasText(clientSecret)) {
                throw new InvalidConfigurationPropertyValueException(property + ".client-registration", registrationId,
                        "The client registration names the client: leave client-id and client-secret out");
            }
            Registered registration = (registrations != null) ? registrations.find(registrationId) : null;
            if (registration == null) {
                throw new InvalidConfigurationPropertyValueException(property + ".client-registration", registrationId,
                        "There is no such client registration at spring.security.oauth2.client.registration");
            }
            if (StringUtils.hasText(registration.issuer()) && !registration.issuer().equals(issuer)) {
                // the tokens of one authorization server are not shown to another
                throw new InvalidConfigurationPropertyValueException(property + ".client-registration", registrationId,
                        "The client registration is a client of " + SsfUris.forMessage(registration.issuer())
                                + ", not of " + SsfUris.forMessage(issuer));
            }
            authentication = ClientAuthentication.from(registration.authenticationMethod());
            if (authentication == null) {
                throw new InvalidConfigurationPropertyValueException(property + ".client-registration", registrationId,
                        "The client registration authenticates with " + registration.authenticationMethod()
                                + "; for introspection it has to be client_secret_basic, client_secret_post or "
                                + "client_secret_jwt");
            }
            clientId = registration.clientId();
            clientSecret = registration.clientSecret();
            endpoint = StringUtils.hasText(endpoint) ? endpoint : registration.introspectionEndpoint();
            if (!StringUtils.hasText(endpoint)) {
                throw new InvalidConfigurationPropertyValueException(property + ".uri",
                        SsfTransmitterAutoConfiguration.shown(endpoint),
                        "The metadata of the provider of the client registration names no introspection endpoint: "
                                + "set it");
            }
        }
        return new SsfReceiverSettings.Introspection(endpoint, clientId, clientSecret, authentication,
                introspection.getClientAssertionAudience());
    }

    /**
     * What verifies the access tokens of an issuer, with the {@code JwtDecoder} of Spring
     * Security: with its keys from the place that is configured, or from the one its
     * metadata names, which is read when the first token of it comes, so that the
     * application starts without it. The metadata is read by the library and not by
     * Spring Security, which would call whatever the issuer and its metadata name: plain
     * {@code http} is for this machine and for what
     * {@code easyssf.transmitter.oauth2.insecure-urls} allows.
     */
    static SsfAccessTokenVerifier verifier(String issuer, String jwkSetUri, SsfHttpClient httpClient,
            SsfOAuth2Settings settings) {
        String keys = StringUtils.hasText(jwkSetUri) ? jwkSetUri
                : SsfAuthorizationServerMetadata.jwkSetUri(issuer, httpClient, settings).toString();
        // an RSA or EC signature, as the verifier of the library takes
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(keys)
            .validateType(false)
            .jwsAlgorithms((algorithms) -> algorithms.addAll(List.of(SignatureAlgorithm.values())))
            .build();
        // RFC 9068, section 2.1 names at+jwt, which section 4 also has as
        // application/at+jwt; authorization servers that are older say JWT or nothing.
        // The validators Spring Security has by default take JWT only, so they are
        // named here: the time, the issuer and the type
        JwtTypeValidator type = new JwtTypeValidator("at+jwt", "application/at+jwt", "JWT");
        type.setAllowEmpty(true);
        // RFC 9068, section 2.2: an access token says when it expires. Spring Security
        // takes one that does not, and nothing after it looks at the time
        JwtTimestampValidator time = new JwtTimestampValidator();
        time.setAllowEmptyExpiryClaim(false);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(time, new JwtIssuerValidator(issuer), type));
        return new JwtDecoderSsfAccessTokenVerifier(decoder);
    }

    private static Resolved resolve(String name, SsfTransmitterProperties.Receiver receiver,
            ClientRegistrationLookup registrations) {
        String property = "easyssf.transmitter.receivers." + name;
        String issuer = receiver.getIssuerUri();
        String jwkSetUri = receiver.getJwkSetUri();
        String clientId = receiver.getClientId();
        if (StringUtils.hasText(receiver.getClientRegistration())) {
            Registered registration = (registrations != null) ? registrations.find(receiver.getClientRegistration())
                    : null;
            if (registration == null) {
                throw new InvalidConfigurationPropertyValueException(property + ".client-registration",
                        receiver.getClientRegistration(),
                        "There is no such client registration at " + "spring.security.oauth2.client.registration");
            }
            // what the receiver says itself comes first
            issuer = StringUtils.hasText(issuer) ? issuer : registration.issuer();
            jwkSetUri = StringUtils.hasText(jwkSetUri) ? jwkSetUri : registration.jwkSetUri();
            clientId = StringUtils.hasText(clientId) ? clientId : registration.clientId();
        }
        if (!StringUtils.hasText(issuer)) {
            throw new InvalidConfigurationPropertyValueException(property + ".issuer-uri",
                    SsfTransmitterAutoConfiguration.shown(issuer),
                    "The issuer of the access tokens of the receiver is not known: set it, or the issuer-uri of the "
                            + "provider of its client registration");
        }
        // a client of another authorization server is named by its identifier there
        return new Resolved(issuer, jwkSetUri, StringUtils.hasText(clientId) ? clientId : name);
    }

    /**
     * What a client registration says of a receiver.
     */
    record Resolved(
            String issuer,
            String jwkSetUri,
            String clientId
    ) {
    }

    /**
     * A client registration of the application, as far as it matters here.
     *
     * @param introspectionEndpoint from the metadata of its provider, {@code null} if
     * that names none or was not read
     */
    record Registered(
            String issuer,
            String jwkSetUri,
            String clientId,
            String clientSecret,
            String authenticationMethod,
            String introspectionEndpoint
    ) {

        @Override
        public String toString() {
            // without the secret
            return "Registered[issuer=" + this.issuer + ", clientId=" + this.clientId + "]";
        }

    }

    /**
     * Finds a Spring Security client registration, where the application has any.
     */
    @FunctionalInterface
    interface ClientRegistrationLookup {

        Registered find(String registrationId);

    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ClientRegistrationRepository.class)
    static class ClientRegistrations {

        @Bean
        ClientRegistrationLookup ssfClientRegistrationLookup(ObjectProvider<ClientRegistrationRepository> repository) {
            return (registrationId) -> {
                ClientRegistrationRepository registrations = repository.getIfAvailable();
                ClientRegistration registration = (registrations != null)
                        ? registrations.findByRegistrationId(registrationId) : null;
                if (registration == null) {
                    return null;
                }
                ClientRegistration.ProviderDetails provider = registration.getProviderDetails();
                // RFC 8414, section 2
                Object introspectionEndpoint = provider.getConfigurationMetadata().get("introspection_endpoint");
                return new Registered(provider.getIssuerUri(), provider.getJwkSetUri(), registration.getClientId(),
                        registration.getClientSecret(),
                        (registration.getClientAuthenticationMethod() != null)
                                ? registration.getClientAuthenticationMethod().getValue() : null,
                        (introspectionEndpoint instanceof String endpoint) ? endpoint : null);
            };
        }

    }

}
