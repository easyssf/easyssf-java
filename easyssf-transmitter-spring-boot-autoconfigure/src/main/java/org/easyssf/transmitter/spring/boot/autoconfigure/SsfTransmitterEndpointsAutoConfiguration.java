package org.easyssf.transmitter.spring.boot.autoconfigure;

import org.easyssf.transmitter.http.SsfTransmitterEndpoints;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.easyssf.transmitter.spring.boot.web.SsfTransmitterMvcEndpoints;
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
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * {@link AutoConfiguration Auto-configuration} that serves the endpoints of the
 * transmitters in a Spring MVC application: transmitter metadata (SSF 1.0, section 7),
 * JWK Set, stream management (section 8.1) and poll delivery (RFC 8936).
 */
@AutoConfiguration(after = SsfTransmitterAutoConfiguration.class)
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnWebApplication(type = Type.SERVLET)
@ConditionalOnClass({ DispatcherServlet.class, RouterFunction.class, SsfTransmitterEndpoints.class })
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
     */
    @Bean
    RouterFunction<ServerResponse> ssfTransmitterRouterFunction(SsfTransmitterMvcEndpoints endpoints) {
        // the handler itself, not a reference to its method: Spring MVC asks the handler
        // of a route what a page of another origin may ask
        return RouterFunctions.route(endpoints::matches, endpoints);
    }

}
