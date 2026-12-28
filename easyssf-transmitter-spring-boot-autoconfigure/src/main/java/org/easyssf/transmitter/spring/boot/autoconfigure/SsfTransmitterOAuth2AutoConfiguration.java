package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.spring.boot.SsfReceiverAuthenticatorContribution;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.easyssf.transmitter.spring.boot.oauth2.IssuerSsfReceiverAuthenticator;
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
 * verifies their access tokens as a resource server does; what a token has to be like is
 * at {@code easyssf.transmitter.oauth2.*}.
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
            SsfReceiverRegistrationStore receiverRegistrations,
            ObjectProvider<ClientRegistrationLookup> registrations) {
        Map<IssuerSsfReceiverAuthenticator.Client, String> receivers = new LinkedHashMap<>();
        Map<String, String> jwkSetUris = new LinkedHashMap<>();
        properties.getReceivers().forEach((name, receiver) -> {
            if (!receiver.isClient() || !receiver.isClientOfAnotherIssuer()) {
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
        });
        if (receivers.isEmpty()) {
            return () -> SsfReceiverAuthenticator.anyOf(List.of());
        }
        SsfTransmitterProperties.Oauth2 oauth2 = properties.getOauth2();
        IssuerSsfReceiverAuthenticator authenticator = new IssuerSsfReceiverAuthenticator(receivers,
                decoders(jwkSetUris));
        authenticator.setManageScope(oauth2.getManageScope());
        authenticator.setReadScope(oauth2.getReadScope());
        authenticator.setClientCredentialsOnly(oauth2.isClientCredentialsOnly());
        authenticator.setAudiences(oauth2.getAudiences());
        if (!oauth2.getClientIdClaims().isEmpty()) {
            authenticator.setClientIdClaims(oauth2.getClientIdClaims());
        }
        if (!oauth2.getClientTokenClaims().isEmpty()) {
            authenticator.setClientTokenClaims(oauth2.getClientTokenClaims());
        }
        authenticator.setReceiverRegistrations(receiverRegistrations);
        logger.info("SSF receivers that are clients of other authorization servers: " + receivers.values());
        return () -> authenticator;
    }

    /**
     * What verifies the access tokens of an issuer: with its keys from the place that is
     * configured, or from its metadata, which is read when the first token of it comes,
     * so that the application starts without it.
     */
    private static Function<String, JwtDecoder> decoders(Map<String, String> jwkSetUris) {
        return (issuer) -> {
            String jwkSetUri = jwkSetUris.get(issuer);
            if (jwkSetUri == null) {
                return JwtDecoders.fromIssuerLocation(issuer);
            }
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
            return decoder;
        };
    }

    private static Resolved resolve(String name, SsfTransmitterProperties.Receiver receiver,
            ClientRegistrationLookup registrations) {
        String property = "easyssf.transmitter.receivers." + name;
        String issuer = receiver.getIssuerUri();
        String jwkSetUri = receiver.getJwkSetUri();
        String clientId = receiver.getClientId();
        if (StringUtils.hasText(receiver.getClientRegistration())) {
            Resolved registration = (registrations != null) ? registrations.find(receiver.getClientRegistration())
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
     * Finds a Spring Security client registration, where the application has any.
     */
    @FunctionalInterface
    interface ClientRegistrationLookup {

        Resolved find(String registrationId);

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
                return new Resolved(registration.getProviderDetails().getIssuerUri(),
                        registration.getProviderDetails().getJwkSetUri(), registration.getClientId());
            };
        }

    }

}
