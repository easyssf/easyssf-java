package org.easyssf.receiver.spring.boot.autoconfigure;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

import org.easyssf.receiver.spring.boot.SsfReceiverProperties;
import org.easyssf.receiver.spring.boot.SsfRemoteTransmitterFactory;
import org.easyssf.receiver.spring.boot.SsfRemoteTransmitterProperties;
import org.easyssf.receiver.spring.boot.SsfRemoteTransmitterProperties.Oauth2.ClientAuthenticationMethod;
import org.easyssf.receiver.transmitter.SsfRemoteTransmitter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.util.StringUtils;

/**
 * {@link AutoConfiguration Auto-configuration} that lets a receiver name a client
 * registration of Spring Security in place of repeating it:
 * {@code easyssf.receiver.oauth2.client-registration}. An application that logs users in
 * with an identity provider is, as a rule, the same client when it manages its stream
 * there, with the client credentials grant (CAEP Interoperability Profile 1.0, section
 * 2.7.1).
 *
 * <p>
 * The token endpoint, the client id and the client secret of the registration are written
 * into the properties of the receiver when those are bound, before anything reads them;
 * what the properties say themselves stays. The scopes are not taken over: those of a
 * registration are for the login of users, and a token for the stream management API
 * needs others.
 */
@AutoConfiguration
@ConditionalOnClass(ClientRegistrationRepository.class)
@ConditionalOnBooleanProperty(name = "easyssf.receiver.enabled", matchIfMissing = true)
public class SsfReceiverClientRegistrationAutoConfiguration {

    @Bean
    static BeanPostProcessor ssfReceiverClientRegistrations(
            ObjectProvider<ClientRegistrationRepository> registrations) {
        return new BeanPostProcessor() {

            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof SsfReceiverProperties properties) {
                    Map<String, SsfRemoteTransmitterProperties> transmitters = new LinkedHashMap<>();
                    transmitters.put(SsfRemoteTransmitter.DEFAULT_NAME, properties);
                    transmitters.putAll(properties.getTransmitters());
                    transmitters.forEach((name, transmitter) -> apply(name, transmitter.getOauth2(), registrations));
                }
                return bean;
            }

        };
    }

    private static void apply(String name, SsfRemoteTransmitterProperties.Oauth2 oauth2,
            ObjectProvider<ClientRegistrationRepository> registrations) {
        String registrationId = oauth2.getClientRegistration();
        if (!StringUtils.hasText(registrationId)) {
            return;
        }
        String property = SsfRemoteTransmitterFactory.prefix(name) + "oauth2.client-registration";
        // asked for only now: an application without this property keeps the order in
        // which its beans are created
        ClientRegistrationRepository repository = registrations.getIfAvailable();
        ClientRegistration registration = (repository != null) ? repository.findByRegistrationId(registrationId) : null;
        if (registration == null) {
            throw new InvalidConfigurationPropertyValueException(property, registrationId,
                    "There is no client registration of that name under spring.security.oauth2.client.registration");
        }
        if (oauth2.getTokenUri() == null) {
            String tokenUri = registration.getProviderDetails().getTokenUri();
            if (!StringUtils.hasText(tokenUri)) {
                throw new InvalidConfigurationPropertyValueException(property, registrationId,
                        "The provider of that client registration has no token endpoint");
            }
            oauth2.setTokenUri(URI.create(tokenUri));
        }
        if (!StringUtils.hasText(oauth2.getClientId())) {
            oauth2.setClientId(registration.getClientId());
        }
        if (!StringUtils.hasText(oauth2.getClientSecret())) {
            oauth2.setClientSecret(registration.getClientSecret());
        }
        // RFC 6749, section 2.3.1: the secret in the request body, if the registration
        // says so and the receiver was not told another way to authenticate
        if (oauth2.getClientAuthenticationMethod() == ClientAuthenticationMethod.BASIC
                && org.springframework.security.oauth2.core.ClientAuthenticationMethod.CLIENT_SECRET_POST
                    .equals(registration.getClientAuthenticationMethod())) {
            oauth2.setClientAuthenticationMethod(ClientAuthenticationMethod.POST);
        }
    }

}
