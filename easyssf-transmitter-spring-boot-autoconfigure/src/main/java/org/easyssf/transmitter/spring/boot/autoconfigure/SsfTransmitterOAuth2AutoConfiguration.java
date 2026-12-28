package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.oauth2.AccessTokenSsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.oauth2.HttpSsfTokenIntrospector;
import org.easyssf.transmitter.auth.oauth2.HttpSsfTokenIntrospector.ClientAuthentication;
import org.easyssf.transmitter.auth.oauth2.IntrospectionSsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.oauth2.IssuerSsfReceiverAuthenticator;
import org.easyssf.transmitter.auth.oauth2.SsfAccessTokenVerifier;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.spring.boot.SsfReceiverAuthenticatorContribution;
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
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtValidators;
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
        Map<IssuerSsfReceiverAuthenticator.Client, String> receivers = new LinkedHashMap<>();
        Map<String, String> jwkSetUris = new LinkedHashMap<>();
        Map<String, IntrospectionClient> introspections = new LinkedHashMap<>();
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
                            byUri ? introspection.getUri() : introspection.getClientRegistration(),
                            "Only the access tokens of another authorization server are introspected: name it with "
                                    + "issuer-uri or client-registration");
                }
                return;
            }
            Resolved resolved = resolve(name, receiver, registrations.getIfAvailable());
            if (receivers.putIfAbsent(new IssuerSsfReceiverAuthenticator.Client(resolved.issuer(), resolved.clientId()),
                    name) != null) {
                throw new InvalidConfigurationPropertyValueException(
                        "easyssf.transmitter.receivers." + name + ".client-id", resolved.clientId(),
                        "Another receiver is this client of " + resolved.issuer() + " already");
            }
            if (StringUtils.hasText(resolved.jwkSetUri())) {
                jwkSetUris.put(resolved.issuer(), resolved.jwkSetUri());
            }
            if (introspected) {
                IntrospectionClient client = introspectionClient(property, introspection, resolved.issuer(),
                        registrations.getIfAvailable());
                IntrospectionClient other = introspections.putIfAbsent(resolved.issuer(), client);
                // one authorization server is asked in one way
                if (other != null && !other.equals(client)) {
                    throw new InvalidConfigurationPropertyValueException(property + ".uri", client.uri(),
                            "Another receiver of " + resolved.issuer() + " names another introspection endpoint or "
                                    + "client for it: say it at one of them");
                }
            }
        });
        if (introspections.size() > 1) {
            // an opaque token does not say whose it is: with two authorization servers
            // to ask, the token of the one would be shown to the other (RFC 7662, section
            // 4)
            throw new InvalidConfigurationPropertyValueException("easyssf.transmitter.receivers", null,
                    "The access tokens of more than one authorization server are to be introspected: "
                            + String.join(", ", introspections.keySet()) + ". An opaque token does not say which of "
                            + "them issued it and would be shown to all of them. Introspect at one, and have the "
                            + "others issue JWTs, or declare a SsfReceiverAuthenticatorContribution that knows "
                            + "which token goes where");
        }
        if (receivers.isEmpty()) {
            return () -> SsfReceiverAuthenticator.anyOf(List.of());
        }
        SsfTransmitterProperties.Oauth2 oauth2 = properties.getOauth2();
        List<SsfReceiverAuthenticator> authenticators = new ArrayList<>();
        // the receivers of an issuer that is asked are all asked about
        Map<IssuerSsfReceiverAuthenticator.Client, String> verified = new LinkedHashMap<>();
        receivers.forEach((client, name) -> {
            if (!introspections.containsKey(client.issuer())) {
                verified.put(client, name);
            }
        });
        if (!verified.isEmpty()) {
            IssuerSsfReceiverAuthenticator authenticator = new IssuerSsfReceiverAuthenticator(verified,
                    decoders(jwkSetUris));
            configure(authenticator, oauth2, receiverRegistrations);
            authenticator.setAudiences(oauth2.getAudiences());
            if (!oauth2.getClientIdClaims().isEmpty()) {
                authenticator.setClientIdClaims(oauth2.getClientIdClaims());
            }
            if (!oauth2.getClientTokenClaims().isEmpty()) {
                authenticator.setClientTokenClaims(oauth2.getClientTokenClaims());
            }
            authenticators.add(authenticator);
        }
        SsfHttpClient client = httpClient.getIfAvailable(JdkSsfHttpClient::new);
        introspections.forEach((issuer, introspection) -> {
            Map<String, String> introspected = new LinkedHashMap<>();
            receivers.forEach((receiver, name) -> {
                if (receiver.issuer().equals(issuer)) {
                    introspected.put(receiver.clientId(), name);
                }
            });
            IntrospectionSsfReceiverAuthenticator authenticator = new IntrospectionSsfReceiverAuthenticator(issuer,
                    introspected,
                    HttpSsfTokenIntrospector
                        .builder(URI.create(introspection.uri()), introspection.clientId(),
                                introspection.clientSecret())
                        .authentication(introspection.authentication())
                        .audience(introspection.assertionAudience())
                        .httpClient(client)
                        .build());
            configure(authenticator, oauth2, receiverRegistrations);
            authenticator.setAudiences(oauth2.getAudiences());
            if (!oauth2.getClientIdClaims().isEmpty()) {
                authenticator.setClientIdClaims(oauth2.getClientIdClaims());
            }
            if (!oauth2.getClientTokenClaims().isEmpty()) {
                authenticator.setClientTokenClaims(oauth2.getClientTokenClaims());
            }
            authenticator.setCacheDuration(oauth2.getIntrospectionCacheDuration());
            authenticators.add(authenticator);
            logger.info("The access tokens of " + issuer + " are introspected at " + introspection.uri());
        });
        logger.info("SSF receivers that are clients of other authorization servers: " + receivers.values());
        SsfReceiverAuthenticator authenticator = (authenticators.size() == 1) ? authenticators.getFirst()
                : SsfReceiverAuthenticator.anyOf(authenticators);
        return () -> authenticator;
    }

    private static void configure(AccessTokenSsfReceiverAuthenticator authenticator,
            SsfTransmitterProperties.Oauth2 oauth2, SsfReceiverRegistrationStore receiverRegistrations) {
        authenticator.setManageScope(oauth2.getManageScope());
        authenticator.setReadScope(oauth2.getReadScope());
        authenticator.setClientCredentialsOnly(oauth2.isClientCredentialsOnly());
        authenticator.setReceiverRegistrations(receiverRegistrations);
        authenticator.setDpopProofVerifier(new SpringSsfDpopProofVerifier());
    }

    /**
     * RFC 7662, section 2.1: the endpoint is called by a client that authenticates, and
     * with TLS, as the token and the secret go there. The client is the one that is
     * named, or a client registration of the application.
     */
    private static IntrospectionClient introspectionClient(String property,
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
                        "The client registration is a client of " + registration.issuer() + ", not of " + issuer);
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
                throw new InvalidConfigurationPropertyValueException(property + ".uri", endpoint,
                        "The metadata of the provider of the client registration names no introspection endpoint: "
                                + "set it");
            }
        }
        URI uri;
        try {
            uri = URI.create(endpoint);
        }
        catch (IllegalArgumentException ex) {
            uri = null;
        }
        if (uri == null || uri.getHost() == null || !("https".equalsIgnoreCase(uri.getScheme())
                || ("http".equalsIgnoreCase(uri.getScheme()) && isLoopback(uri.getHost())))) {
            throw new InvalidConfigurationPropertyValueException(property + ".uri", endpoint,
                    "The introspection endpoint has to be an https URL, or an http one of this machine");
        }
        if (!StringUtils.hasText(clientId)) {
            throw new InvalidConfigurationPropertyValueException(property + ".client-id", clientId,
                    "The client the transmitter calls the introspection endpoint as is not set: name it, or a "
                            + "client-registration");
        }
        // not the value: it is a secret
        if (!StringUtils.hasText(clientSecret)) {
            throw new InvalidConfigurationPropertyValueException(property + ".client-secret", null,
                    "The secret of the client the transmitter calls the introspection endpoint as is not set");
        }
        // RFC 7518, section 3.2: the secret is the key of HS256
        if (authentication == ClientAuthentication.CLIENT_SECRET_JWT
                && clientSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new InvalidConfigurationPropertyValueException(property + ".client-registration", registrationId,
                    "The secret of the client registration is too short to sign with: client_secret_jwt needs 32 "
                            + "bytes or more");
        }
        // RFC 7523, section 3 leaves open how the authorization server is named
        String assertionAudience = StringUtils.hasText(introspection.getClientAssertionAudience())
                ? introspection.getClientAssertionAudience() : issuer;
        return new IntrospectionClient(endpoint, clientId, clientSecret, authentication, assertionAudience);
    }

    private static boolean isLoopback(String host) {
        return host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]");
    }

    /**
     * What verifies the access tokens of an issuer: with its keys from the place that is
     * configured, or from its metadata, which is read when the first token of it comes,
     * so that the application starts without it.
     */
    private static Function<String, SsfAccessTokenVerifier> decoders(Map<String, String> jwkSetUris) {
        return (issuer) -> {
            String jwkSetUri = jwkSetUris.get(issuer);
            if (jwkSetUri == null) {
                return new JwtDecoderSsfAccessTokenVerifier(JwtDecoders.fromIssuerLocation(issuer));
            }
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
            return new JwtDecoderSsfAccessTokenVerifier(decoder);
        };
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
            throw new InvalidConfigurationPropertyValueException(property + ".issuer-uri", issuer,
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
     * How the introspection endpoint of an authorization server is called.
     */
    record IntrospectionClient(
            String uri,
            String clientId,
            String clientSecret,
            ClientAuthentication authentication,
            String assertionAudience
    ) {

        @Override
        public String toString() {
            // without the secret
            return "IntrospectionClient[uri=" + this.uri + ", clientId=" + this.clientId + "]";
        }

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
