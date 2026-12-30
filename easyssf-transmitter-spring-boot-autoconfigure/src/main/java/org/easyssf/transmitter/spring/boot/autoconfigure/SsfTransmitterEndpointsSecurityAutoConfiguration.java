package org.easyssf.transmitter.spring.boot.autoconfigure;

import org.easyssf.transmitter.spring.boot.web.SsfTransmitterMvcEndpoints;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * {@link AutoConfiguration Auto-configuration} that makes the endpoints of the
 * transmitters reachable for receivers in an application secured with Spring Security. A
 * receiver has no user session and no CSRF token for this application; the endpoints
 * authenticate it by themselves, with the
 * {@link org.easyssf.transmitter.auth.SsfReceiverAuthenticator}, and metadata and JWK Set
 * are public.
 *
 * <p>
 * Spring Boot only applies its default security if the application context has no
 * {@link SecurityFilterChain}. This auto-configuration is therefore processed after the
 * ones that contribute a default, so that adding a filter chain for the transmitter does
 * not switch off the security of the rest of the application.
 */
@AutoConfiguration(after = SsfTransmitterEndpointsAutoConfiguration.class, afterName = {
        "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
        "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration",
        "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration",
        "org.springframework.boot.security.oauth2.client.autoconfigure.servlet.OAuth2ClientWebSecurityAutoConfiguration",
        "org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerAutoConfiguration",
        "org.springframework.boot.security.saml2.autoconfigure.Saml2RelyingPartyAutoConfiguration" })
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass({ SecurityFilterChain.class, HttpSecurity.class })
@ConditionalOnBean({ SsfTransmitterMvcEndpoints.class, HttpSecurity.class })
@ConditionalOnBooleanProperty(name = "easyssf.transmitter.endpoints.security.enabled", matchIfMissing = true)
public final class SsfTransmitterEndpointsSecurityAutoConfiguration {

    /**
     * Order of the filter chain for the endpoints of the transmitters. It is consulted
     * before the filter chains of the application, which usually match any request, and
     * after the one of the push endpoint of a receiver in the same application.
     */
    public static final int FILTER_CHAIN_ORDER = Ordered.HIGHEST_PRECEDENCE + 110;

    @Bean
    @Order(FILTER_CHAIN_ORDER)
    SecurityFilterChain ssfTransmitterSecurityFilterChain(HttpSecurity http, SsfTransmitterMvcEndpoints endpoints) {
        // the requests the endpoints answer, and no other: an issuer may be the root
        http.securityMatcher(endpoints::matches);
        http.authorizeHttpRequests((requests) -> requests.anyRequest().permitAll());
        http.csrf(AbstractHttpConfigurer::disable);
        // what a page of another origin may ask of a transmitter is said by its
        // endpoints, metadata and JWK Set only: the CORS configuration of the
        // application is for its own paths and does not open the others
        http.cors(AbstractHttpConfigurer::disable);
        http.logout(AbstractHttpConfigurer::disable);
        http.requestCache(AbstractHttpConfigurer::disable);
        http.sessionManagement((sessions) -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }

}
