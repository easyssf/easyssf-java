package org.easyssf.transmitter.spring.boot.autoconfigure;

import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.spring.boot.actuate.SsfTransmitterOutboxEndpoint;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

/**
 * {@link AutoConfiguration Auto-configuration} of the Actuator endpoint
 * {@code easyssfoutbox}, the outbox of the transmitter for whoever operates the
 * application, if the application has the Actuator. As with every endpoint but
 * {@code health}, nobody reaches it unless the application exposes it
 * ({@code management.endpoints.web.exposure.include}).
 */
@AutoConfiguration(after = SsfTransmitterAutoConfiguration.class)
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass(Endpoint.class)
@ConditionalOnBean(SsfOutboxStore.class)
public final class SsfTransmitterActuatorAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBooleanProperty(name = "management.endpoint.easyssfoutbox.enabled", matchIfMissing = true)
    SsfTransmitterOutboxEndpoint ssfTransmitterOutboxEndpoint(SsfOutboxStore outbox,
            ObjectProvider<SsfTransmitterAuthorizer> authorizer) {
        return new SsfTransmitterOutboxEndpoint(outbox,
                authorizer.getIfAvailable(() -> SsfTransmitterAuthorizer.ALLOW_ALL));
    }

}
