package org.easyssf.transmitter.spring.boot.autoconfigure;

import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.easyssf.transmitter.spring.boot.health.SsfTransmitterHealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

/**
 * {@link AutoConfiguration Auto-configuration} of the {@code easyssfTransmitter} health
 * indicator, if the application has Spring Boot's health support (Actuator).
 */
@AutoConfiguration(after = SsfTransmitterAutoConfiguration.class)
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass(HealthIndicator.class)
@ConditionalOnBean(SsfOutboxStore.class)
@ConditionalOnEnabledHealthIndicator("easyssf-transmitter")
public final class SsfTransmitterHealthAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "easyssfTransmitterHealthIndicator")
    SsfTransmitterHealthIndicator easyssfTransmitterHealthIndicator(SsfOutboxStore outbox) {
        return new SsfTransmitterHealthIndicator(outbox);
    }

}
