package org.easyssf.transmitter.spring.boot.autoconfigure;

import java.util.Collections;
import java.util.List;

import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.easyssf.transmitter.spring.boot.web.SsfTransmitterMvcEndpoints;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.support.RouterFunctionMapping;

/**
 * {@link AutoConfiguration Auto-configuration} that serves the endpoints of the
 * transmitters in a Spring MVC application: transmitter metadata (SSF 1.0, section 7),
 * JWK Set, stream management (section 8.1) and poll delivery (RFC 8936).
 */
@AutoConfiguration(after = SsfTransmitterAutoConfiguration.class)
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnWebApplication(type = Type.SERVLET)
@ConditionalOnClass({ DispatcherServlet.class, RouterFunctionMapping.class, SsfTransmitterEndpoints.class })
@ConditionalOnBean(SsfTransmitterEndpoints.class)
@ConditionalOnBooleanProperty(name = "easyssf.transmitter.endpoints.enabled", matchIfMissing = true)
public final class SsfTransmitterEndpointsAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    SsfTransmitterMvcEndpoints ssfTransmitterMvcEndpoints(SsfTransmitterEndpoints endpoints,
            SsfTransmitterProperties properties) {
        // also for the endpoints an application declares itself, unless it gave them a
        // limit of their own
        endpoints.setDefaultMaxRequestSize(Math.toIntExact(properties.getEndpoints().getMaxRequestSize().toBytes()));
        endpoints.setDefaultCorsEnabled(properties.getEndpoints().getCors().isEnabled());
        return new SsfTransmitterMvcEndpoints(endpoints);
    }

    /**
     * One route for whatever a transmitter answers: where its endpoints are follows from
     * its issuer, and transmitters may come and go.
     *
     * <p>
     * In a mapping of its own, and not a route in the one Spring MVC has for the routes
     * of the application: that one adds the CORS mappings of the application
     * ({@code WebMvcConfigurer.addCorsMappings}) to what a handler permits, which would
     * let a page of an origin the application permits ask the endpoints that need a
     * token, and makes a mapping with credentials fail every request for the metadata,
     * which permits any origin. It is asked before the mapping of the application, whose
     * order is -1, and is no candidate where the application has a mapping injected.
     *
     * <p>
     * The interceptors of the application see these requests as they see every other:
     * this mapping takes the ones Spring MVC has for the routes of the application, the
     * ones a {@code WebMvcConfigurer} registers and the {@code MappedInterceptor} beans,
     * with their paths. They are the same objects and not made a second time, so an
     * interceptor that counts, a rate limit for instance, counts once.
     */
    @Bean(defaultCandidate = false)
    RouterFunctionMapping ssfTransmitterRouterFunctionMapping(SsfTransmitterMvcEndpoints endpoints,
            @Qualifier("routerFunctionMapping") ObjectProvider<RouterFunctionMapping> applicationMapping) {
        // the handler itself, not a reference to its method: Spring MVC asks the handler
        // of a route what a page of another origin may ask
        RouterFunctionMapping mapping = new RouterFunctionMapping(
                RouterFunctions.route(endpoints::matches, endpoints)) {
            @Override
            protected void detectMappedInterceptors(List<HandlerInterceptor> interceptors) {
                RouterFunctionMapping mvc = applicationMapping.getIfAvailable();
                if (mvc == null) {
                    super.detectMappedInterceptors(interceptors);
                    return;
                }
                // with the MappedInterceptor beans, which that mapping has found already
                HandlerInterceptor[] registered = mvc.getAdaptedInterceptors();
                if (registered != null) {
                    Collections.addAll(interceptors, registered);
                }
            }
        };
        mapping.setOrder(-2);
        return mapping;
    }

}
