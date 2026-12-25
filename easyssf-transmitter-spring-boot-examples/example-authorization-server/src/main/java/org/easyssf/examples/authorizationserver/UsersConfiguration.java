package org.easyssf.examples.authorizationserver;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.session.HttpSessionEventPublisher;

/**
 * The users of the authorization server, and what makes the end of their sessions an
 * event of the application.
 */
@Configuration(proxyBeanMethods = false)
class UsersConfiguration {

    /**
     * Two users whose password is their name, kept in memory.
     */
    @Bean
    InMemoryUserDetailsManager users() {
        return new InMemoryUserDetailsManager(User.withUsername("alice").password("{noop}alice").roles("USER").build(),
                User.withUsername("bob").password("{noop}bob").roles("USER").build());
    }

    /**
     * Publishes a session that ends, by logout or by timeout, as an application event:
     * {@link SecurityEvents} listens for it. The authorization server needs it as well,
     * to know which sessions exist.
     */
    @Bean
    HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }

}
