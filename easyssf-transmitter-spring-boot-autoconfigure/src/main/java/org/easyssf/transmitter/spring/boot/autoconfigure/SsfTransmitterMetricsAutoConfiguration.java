package org.easyssf.transmitter.spring.boot.autoconfigure;

import org.easyssf.transmitter.metrics.MicrometerSsfTransmitterMetrics;
import org.easyssf.transmitter.metrics.SsfTransmitterMetrics;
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

import io.micrometer.core.instrument.MeterRegistry;

/**
 * {@link AutoConfiguration Auto-configuration} that records what the SSF transmitter does
 * with Micrometer, if the application has a {@link MeterRegistry}: the SETs it makes and
 * the streams that get none, pushes and how long receivers take, polls, SETs that were
 * given up, and what waits in the outbox.
 */
@AutoConfiguration(before = SsfTransmitterAutoConfiguration.class, afterName = {
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration" })
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnClass(MeterRegistry.class)
@ConditionalOnBean(MeterRegistry.class)
@ConditionalOnBooleanProperty(name = "easyssf.transmitter.enabled", matchIfMissing = true)
@EnableConfigurationProperties(SsfTransmitterProperties.class)
public final class SsfTransmitterMetricsAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(SsfTransmitterMetrics.class)
    @ConditionalOnBooleanProperty(name = "easyssf.transmitter.metrics.enabled", matchIfMissing = true)
    MicrometerSsfTransmitterMetrics ssfTransmitterMetrics(MeterRegistry meterRegistry,
            SsfTransmitterProperties properties) {
        MicrometerSsfTransmitterMetrics metrics = new MicrometerSsfTransmitterMetrics(meterRegistry);
        metrics.setOutboxCountsMaxAge(properties.getMetrics().getOutboxCountsMaxAge());
        return metrics;
    }

}
