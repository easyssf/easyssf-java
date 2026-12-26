package org.easyssf.receiver.spring.boot.autoconfigure;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import jakarta.servlet.http.HttpSessionListener;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.receiver.event.SsfEventAction;
import org.easyssf.receiver.event.SsfEventActionHandler;
import org.easyssf.receiver.session.SsfSessionTerminationEventHandler;
import org.easyssf.receiver.session.SsfSessionTerminator;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties.OidcClient.SessionAction;
import org.easyssf.receiver.spring.boot.oidcclient.DefaultSsfPrincipalNameResolver;
import org.easyssf.receiver.spring.boot.oidcclient.HttpSessionSsfSessionTerminator;
import org.easyssf.receiver.spring.boot.oidcclient.OidcSsfSessionMatcher;
import org.easyssf.receiver.spring.boot.oidcclient.SpringSessionSsfSessionTerminator;
import org.easyssf.receiver.spring.boot.oidcclient.SsfPrincipalNameResolver;
import org.easyssf.receiver.spring.boot.oidcclient.SsfRequiredAuthenticationListener;
import org.easyssf.receiver.spring.boot.oidcclient.SsfSessionMatcher;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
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

    /**
     * Ends sessions on the events that 'event-actions' maps to an action of the starter,
     * unless the application has an action of that name itself.
     */
    @Bean
    @ConditionalOnMissingBean
    SsfSessionTerminationEventHandler ssfSessionTerminationEventHandler(SsfSessionTerminator sessionTerminator,
            SsfReceiverProperties properties, ObjectProvider<SsfEventAction> actions) {
        Set<String> custom = actions.orderedStream().map(SsfEventAction::name).collect(Collectors.toSet());
        Map<String, String> eventActions = properties.getOidcClient().resolvedEventActions();
        return SsfSessionTerminationEventHandler.builder(sessionTerminator)
            .sessionEventTypes(eventTypesOf(eventActions, SessionAction.TERMINATE_SESSION, custom))
            .userEventTypes(eventTypesOf(eventActions, SessionAction.LOGOUT_USER, custom))
            .reauthenticationEventTypes(eventTypesOf(eventActions, SessionAction.REQUIRE_AUTHENTICATION, custom))
            .loggedEventTypes(eventTypesOf(eventActions, SessionAction.LOG, custom))
            .build();
    }

    /**
     * Keeps a session whose user had to log in again for that user: another user who logs
     * in to it finds nothing of the first.
     */
    @Bean
    @ConditionalOnMissingBean
    SsfRequiredAuthenticationListener ssfRequiredAuthenticationListener() {
        return new SsfRequiredAuthenticationListener();
    }

    /**
     * Applies the actions of the application to the events that 'event-actions' maps to
     * them. An action of the application with the name of one of the starter takes its
     * place.
     */
    @Bean
    @ConditionalOnMissingBean
    SsfEventActionHandler ssfEventActionHandler(SsfReceiverProperties properties,
            ObjectProvider<SsfEventAction> actions) {
        Map<String, SsfEventAction> byName = new LinkedHashMap<>();
        actions.orderedStream().forEach((action) -> byName.putIfAbsent(action.name(), action));
        Set<String> known = new TreeSet<>(byName.keySet());
        for (SessionAction action : SessionAction.values()) {
            known.add(action.actionName());
        }
        Map<String, SsfEventAction> mapped = new LinkedHashMap<>();
        properties.getOidcClient().resolvedEventActions().forEach((eventType, name) -> {
            SsfEventAction action = byName.get(name);
            if (action != null) {
                mapped.put(eventType, action);
            }
            else if (!known.contains(name)) {
                String alias = SsfEventTypes.aliasOf(eventType);
                throw new InvalidConfigurationPropertyValueException(
                        "easyssf.receiver.oidc-client.event-actions."
                                + ((alias != null) ? alias : "[" + eventType + "]"),
                        name, "There is no such action. Known are " + known
                                + "; an application adds one as a SsfEventAction bean with that name");
            }
        });
        return new SsfEventActionHandler(mapped);
    }

    private static List<String> eventTypesOf(Map<String, String> eventActions, SessionAction action,
            Set<String> custom) {
        if (custom.contains(action.actionName())) {
            return List.of();
        }
        return eventActions.entrySet()
            .stream()
            .filter((entry) -> entry.getValue().equals(action.actionName()))
            .map(Map.Entry::getKey)
            .toList();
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
