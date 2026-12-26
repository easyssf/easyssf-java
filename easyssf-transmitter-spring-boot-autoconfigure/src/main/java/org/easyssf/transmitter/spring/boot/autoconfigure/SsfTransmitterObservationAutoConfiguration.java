package org.easyssf.transmitter.spring.boot.autoconfigure;

import org.easyssf.transmitter.observation.MicrometerSsfTransmitterObservations;
import org.easyssf.transmitter.observation.SsfTransmitterObservations;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

import io.micrometer.observation.ObservationRegistry;

/**
 * {@link AutoConfiguration Auto-configuration} that lets a tracer follow an event through
 * the SSF transmitter, if the application has an {@link ObservationRegistry}: the
 * publication of the event, the SET queued for each stream and every push of it, linked
 * across the outbox.
 */
@AutoConfiguration(before = SsfTransmitterAutoConfiguration.class,
        afterName = "org.springframework.boot.micrometer.observation.autoconfigure.ObservationAutoConfiguration")
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass(ObservationRegistry.class)
@ConditionalOnBean(ObservationRegistry.class)
@ConditionalOnBooleanProperty(name = "easyssf.transmitter.enabled", matchIfMissing = true)
@EnableConfigurationProperties(SsfTransmitterProperties.class)
public final class SsfTransmitterObservationAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(SsfTransmitterObservations.class)
    @ConditionalOnBooleanProperty(name = "easyssf.transmitter.observations.enabled", matchIfMissing = true)
    MicrometerSsfTransmitterObservations ssfTransmitterObservations(ObservationRegistry observationRegistry) {
        return new MicrometerSsfTransmitterObservations(observationRegistry);
    }

}
