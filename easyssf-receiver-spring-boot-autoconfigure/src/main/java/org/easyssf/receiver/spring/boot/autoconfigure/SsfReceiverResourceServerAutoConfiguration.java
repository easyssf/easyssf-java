package org.easyssf.receiver.spring.boot.autoconfigure;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.receiver.revocation.InMemorySsfTokenRevocationStore;
import org.easyssf.receiver.revocation.SsfTokenRevocationEventHandler;
import org.easyssf.receiver.revocation.SsfTokenRevocationStore;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties;
import org.easyssf.receiver.spring.boot.resourceserver.SsfRevokedTokenValidator;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;

/**
 * {@link AutoConfiguration Auto-configuration} that lets a resource server reject the
 * access tokens of sessions and users that were revoked by a security event.
 */
@AutoConfiguration(after = SsfReceiverAutoConfiguration.class)
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass({ BearerTokenAuthenticationToken.class, Jwt.class })
@ConditionalOnBean(SsfSetProcessor.class)
@ConditionalOnBooleanProperty(name = "easyssf.receiver.resource-server.enabled", matchIfMissing = true)
public final class SsfReceiverResourceServerAutoConfiguration {

    private static final Log logger = LogFactory.getLog(SsfReceiverResourceServerAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(SsfTokenRevocationStore.class)
    InMemorySsfTokenRevocationStore ssfTokenRevocationStore(SsfReceiverProperties properties) {
        return new InMemorySsfTokenRevocationStore(properties.getResourceServer().getRevocationTtl());
    }

    @Bean
    @ConditionalOnMissingBean
    SsfRevokedTokenValidator ssfRevokedTokenValidator(SsfTokenRevocationStore revocationStore) {
        return new SsfRevokedTokenValidator(revocationStore);
    }

    @Bean
    @ConditionalOnMissingBean
    SsfTokenRevocationEventHandler ssfTokenRevocationEventHandler(SsfTokenRevocationStore revocationStore,
            SsfReceiverProperties properties) {
        return new SsfTokenRevocationEventHandler(revocationStore, properties.getResourceServer().getEventTypes());
    }

    /**
     * Says at the start when a {@link JwtDecoder} of the application may not ask the
     * {@link SsfRevokedTokenValidator}. Spring Boot gives the validator to the decoder it
     * configures; a decoder the application declares has the validators the application
     * gave it, and without this one the access tokens of a revoked session or user are
     * accepted until they expire, with nothing to show for it.
     *
     * <p>
     * What a decoder validates with cannot be asked of it. So the check goes by what the
     * bean was made from: a decoder, or the configuration class that declares it, that
     * was given the validator or the revocation store is taken to use it. A decoder that
     * gets the validator in another way is warned about although nothing is wrong.
     */
    @Bean
    static SmartInitializingSingleton ssfRevokedTokenValidatorCheck(ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            Set<String> revocation = new HashSet<>();
            revocation.addAll(List.of(beanFactory.getBeanNamesForType(SsfRevokedTokenValidator.class, false, false)));
            revocation.addAll(List.of(beanFactory.getBeanNamesForType(SsfTokenRevocationStore.class, false, false)));
            for (String decoder : beanFactory.getBeanNamesForType(JwtDecoder.class, false, false)) {
                String declaredBy = beanFactory.containsBeanDefinition(decoder)
                        ? beanFactory.getBeanDefinition(decoder).getFactoryBeanName() : null;
                Class<?> declaring = (declaredBy != null) ? beanFactory.getType(declaredBy, false) : null;
                if (declaring != null && declaring.getName().startsWith("org.springframework.boot.")) {
                    // the decoder of Spring Boot, which has every OAuth2TokenValidator
                    // bean
                    continue;
                }
                Set<String> givenTo = new HashSet<>(List.of(beanFactory.getDependenciesForBean(decoder)));
                if (declaredBy != null) {
                    givenTo.addAll(List.of(beanFactory.getDependenciesForBean(declaredBy)));
                }
                if (Collections.disjoint(givenTo, revocation)) {
                    logger.warn("The JwtDecoder bean '" + decoder + "' is declared by the application and was not "
                            + "given the SsfRevokedTokenValidator: unless it has that validator, the access tokens "
                            + "of a session or user that a security event revoked are accepted until they expire. "
                            + "Add the SsfRevokedTokenValidator bean to the validators of the decoder, or set "
                            + "easyssf.receiver.resource-server.enabled=false if this application is to revoke "
                            + "no tokens.");
                }
            }
        };
    }

}
