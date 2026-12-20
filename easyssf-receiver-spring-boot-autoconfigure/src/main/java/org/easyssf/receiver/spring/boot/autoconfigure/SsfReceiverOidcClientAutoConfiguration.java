package org.easyssf.receiver.spring.boot.autoconfigure;

import jakarta.servlet.http.HttpSessionListener;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.receiver.session.SsfSessionTerminationEventHandler;
import org.easyssf.receiver.session.SsfSessionTerminator;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties;
import org.easyssf.receiver.spring.boot.oidcclient.DefaultSsfPrincipalNameResolver;
import org.easyssf.receiver.spring.boot.oidcclient.HttpSessionSsfSessionTerminator;
import org.easyssf.receiver.spring.boot.oidcclient.OidcSsfSessionMatcher;
import org.easyssf.receiver.spring.boot.oidcclient.SpringSessionSsfSessionTerminator;
import org.easyssf.receiver.spring.boot.oidcclient.SsfPrincipalNameResolver;
import org.easyssf.receiver.spring.boot.oidcclient.SsfSessionMatcher;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.util.ClassUtils;

/**
 * {@link AutoConfiguration Auto-configuration} that lets an application that logs users
 * in with OpenID Connect terminate their local sessions when the identity provider
 * revokes a session or changes a credential.
 */
@AutoConfiguration(after = SsfReceiverAutoConfiguration.class)
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnWebApplication(type = Type.SERVLET)
@ConditionalOnClass({ ClientRegistration.class, OidcUser.class, HttpSessionSecurityContextRepository.class,
        HttpSessionListener.class })
@ConditionalOnBean(SsfSetProcessor.class)
@ConditionalOnBooleanProperty(name = "easyssf.receiver.oidc-client.enabled", matchIfMissing = true)
public final class SsfReceiverOidcClientAutoConfiguration {

    private static final String SESSION_REPOSITORY = "org.springframework.session.SessionRepository";

    private static final Log logger = LogFactory.getLog(SsfReceiverOidcClientAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean(SsfSessionMatcher.class)
    OidcSsfSessionMatcher ssfSessionMatcher(SsfReceiverProperties properties) {
        return new OidcSsfSessionMatcher(properties.getOidcClient().getScimAttributeClaims());
    }

    /**
     * For the sessions of the servlet container, unless the application keeps them in a
     * store of Spring Session that finds them by principal name (see
     * {@link SpringSessionConfiguration}) or has a terminator of its own.
     */
    @Bean
    @ConditionalOnMissingBean(SsfSessionTerminator.class)
    HttpSessionSsfSessionTerminator ssfSessionTerminator(SsfSessionMatcher sessionMatcher,
            ListableBeanFactory beanFactory) {
        if (ClassUtils.isPresent(SESSION_REPOSITORY, getClass().getClassLoader()) && beanFactory.getBeanNamesForType(
                ClassUtils.resolveClassName(SESSION_REPOSITORY, getClass().getClassLoader()), false,
                false).length > 0) {
            // the servlet container has no sessions then, and the store cannot be asked
            // for those of a user
            logger.warn("The sessions are kept by Spring Session in a repository that does not find them by "
                    + "principal name, so SSF events cannot terminate them. Use a repository that does, for Redis "
                    + "with spring.session.data.redis.repository-type=indexed, or provide a SsfSessionTerminator "
                    + "bean for the session store.");
        }
        return new HttpSessionSsfSessionTerminator(sessionMatcher);
    }

    @Bean
    @ConditionalOnMissingBean
    SsfSessionTerminationEventHandler ssfSessionTerminationEventHandler(SsfSessionTerminator sessionTerminator,
            SsfReceiverProperties properties) {
        SsfReceiverProperties.OidcClient oidcClient = properties.getOidcClient();
        return new SsfSessionTerminationEventHandler(sessionTerminator, oidcClient.getSessionEventTypes(),
                oidcClient.getUserEventTypes());
    }

    /**
     * For an application that keeps its sessions with Spring Session in a store that
     * finds them by principal name: the sessions are terminated there, for all instances
     * of the application, instead of in the servlet container of the instance that
     * received the event. A member class, so that its terminator is there before the one
     * for the sessions of the servlet container is considered.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(FindByIndexNameSessionRepository.class)
    @ConditionalOnBean(FindByIndexNameSessionRepository.class)
    static class SpringSessionConfiguration {

        @Bean
        @ConditionalOnMissingBean(SsfPrincipalNameResolver.class)
        DefaultSsfPrincipalNameResolver ssfPrincipalNameResolver(SsfReceiverProperties properties) {
            return new DefaultSsfPrincipalNameResolver(properties.getOidcClient().getScimAttributeClaims());
        }

        @Bean
        @ConditionalOnMissingBean(SsfSessionTerminator.class)
        SpringSessionSsfSessionTerminator<?> ssfSpringSessionTerminator(
                FindByIndexNameSessionRepository<? extends Session> sessions, SsfSessionMatcher sessionMatcher,
                SsfPrincipalNameResolver principalNameResolver) {
            return new SpringSessionSsfSessionTerminator<>(sessions, sessionMatcher, principalNameResolver);
        }

    }

}
