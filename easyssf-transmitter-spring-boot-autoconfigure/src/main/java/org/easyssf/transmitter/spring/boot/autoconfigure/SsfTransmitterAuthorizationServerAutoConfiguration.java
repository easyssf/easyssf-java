package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.util.List;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.transmitter.SsfTransmitter;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.set.NimbusSsfSetSigner;
import org.easyssf.transmitter.set.SsfSetSigner;
import org.easyssf.transmitter.spring.boot.SsfReceiverAuthenticatorContribution;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.easyssf.transmitter.spring.boot.authorizationserver.AuthorizationServerSsfReceiverAuthenticator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.util.StringUtils;

import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.KeyType;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;

/**
 * {@link AutoConfiguration Auto-configuration} for an application that is a Spring
 * Authorization Server and an SSF transmitter, as an identity provider is: its clients
 * are the receivers, known by an access token it issued to them with a scope of
 * {@code easyssf.transmitter.authorization-server.*}, and the SETs are signed with its
 * key, unless {@code easyssf.transmitter.signing.jwk-location} names another.
 *
 * <p>
 * It contributes its beans before {@link SsfTransmitterAutoConfiguration} would
 * contribute the ones that know of no authorization server.
 */
@AutoConfiguration(before = SsfTransmitterAutoConfiguration.class, afterName = {
        "org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerAutoConfiguration",
        "org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerJwtAutoConfiguration" })
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass({ SsfTransmitter.class, RegisteredClientRepository.class, JwtDecoder.class, JWKSource.class })
@ConditionalOnBean(RegisteredClientRepository.class)
@ConditionalOnProperty(name = { "easyssf.transmitter.enabled", "easyssf.transmitter.authorization-server.enabled" },
        havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(SsfTransmitterProperties.class)
public final class SsfTransmitterAuthorizationServerAutoConfiguration {

    private static final Log logger = LogFactory.getLog(SsfTransmitterAuthorizationServerAutoConfiguration.class);

    /**
     * The clients of the authorization server as receivers, next to the receivers the
     * starter knows otherwise.
     */
    @Bean
    @ConditionalOnMissingBean(name = "ssfAuthorizationServerReceivers")
    SsfReceiverAuthenticatorContribution ssfAuthorizationServerReceivers(SsfTransmitterProperties properties,
            RegisteredClientRepository clients, ObjectProvider<OAuth2AuthorizationService> authorizations,
            ObjectProvider<JwtDecoder> jwtDecoder, SsfReceiverRegistrationStore receiverRegistrations) {
        OAuth2AuthorizationService authorizationService = authorizations.getIfAvailable();
        JwtDecoder decoder = jwtDecoder.getIfAvailable();
        if (authorizationService == null && decoder == null) {
            return () -> SsfReceiverAuthenticator.anyOf(List.of());
        }
        checkClients(properties, clients);
        SsfTransmitterProperties.Oauth2 oauth2 = properties.getOauth2();
        AuthorizationServerSsfReceiverAuthenticator clientsAsReceivers = new AuthorizationServerSsfReceiverAuthenticator(
                clients, authorizationService, decoder);
        clientsAsReceivers.setManageScope(oauth2.getManageScope());
        clientsAsReceivers.setReadScope(oauth2.getReadScope());
        clientsAsReceivers.setClientCredentialsOnly(oauth2.isClientCredentialsOnly());
        clientsAsReceivers.setReceiverRegistrations(receiverRegistrations);
        clientsAsReceivers.setConfiguredClientsOnly(properties.getAuthorizationServer().isConfiguredClientsOnly());
        logger.info((properties.getAuthorizationServer().isConfiguredClientsOnly()
                ? "The clients of the authorization server under easyssf.transmitter.receivers"
                : "The clients of the authorization server") + " are SSF receivers with an access token of scope "
                + oauth2.getManageScope() + " or " + oauth2.getReadScope());
        return () -> clientsAsReceivers;
    }

    /**
     * The receivers of the properties that are clients of the authorization server have
     * to be clients it has. One that is not is most likely a typing error, so the
     * application does not start with it.
     */
    private static void checkClients(SsfTransmitterProperties properties, RegisteredClientRepository clients) {
        SsfTransmitterProperties.Oauth2 settings = properties.getOauth2();
        properties.getReceivers().forEach((name, receiver) -> {
            if (!receiver.isClient() || receiver.isClientOfAnotherIssuer()) {
                return;
            }
            String clientId = StringUtils.hasText(receiver.getClientId()) ? receiver.getClientId() : name;
            RegisteredClient client = clients.findByClientId(clientId);
            if (client == null) {
                throw new InvalidConfigurationPropertyValueException(
                        "easyssf.transmitter.receivers." + name + ".client-id", clientId,
                        "The authorization server has no client with this identifier");
            }
            if (!client.getScopes().contains(settings.getManageScope())
                    && !client.getScopes().contains(settings.getReadScope())) {
                logger.warn("The client " + clientId + " is the SSF receiver " + name + ", but has neither the scope "
                        + settings.getManageScope() + " nor " + settings.getReadScope()
                        + ": it gets no access token the transmitter accepts");
            }
        });
    }

    /**
     * Signs the SETs with the first signing key of the authorization server, so that a
     * receiver that trusts its ID tokens has one key to trust.
     */
    @Bean
    @ConditionalOnMissingBean(SsfSetSigner.class)
    @ConditionalOnBean(JWKSource.class)
    @ConditionalOnProperty("easyssf.transmitter.issuer")
    NimbusSsfSetSigner ssfSetSigner(SsfTransmitterProperties properties, JWKSource<SecurityContext> jwkSource) {
        if (properties.getSigning().getJwkLocation() != null) {
            return SsfTransmitterAutoConfiguration.signer(properties.getSigning().getJwkLocation());
        }
        JWKSelector signingKeys = new JWKSelector(
                new JWKMatcher.Builder().privateOnly(true).keyTypes(KeyType.RSA, KeyType.EC).build());
        try {
            JWK key = jwkSource.get(signingKeys, null)
                .stream()
                .filter((candidate) -> candidate.getKeyUse() == null || KeyUse.SIGNATURE.equals(candidate.getKeyUse()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "The authorization server has no RSA or EC key to sign with: set "
                                + "easyssf.transmitter.signing.jwk-location or declare an SsfSetSigner"));
            return new NimbusSsfSetSigner(key, SsfTransmitterAutoConfiguration.algorithm(key));
        }
        catch (KeySourceException ex) {
            throw new IllegalStateException("The signing keys of the authorization server could not be read", ex);
        }
    }

}
