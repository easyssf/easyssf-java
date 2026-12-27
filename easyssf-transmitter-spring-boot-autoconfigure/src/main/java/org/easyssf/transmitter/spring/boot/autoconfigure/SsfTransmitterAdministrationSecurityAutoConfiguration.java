package org.easyssf.transmitter.spring.boot.autoconfigure;

import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.spring.boot.SsfTransmitterProperties;
import org.easyssf.transmitter.spring.boot.security.AuthoritySsfTransmitterAuthorizer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * {@link AutoConfiguration Auto-configuration} of who may operate the transmitter, if the
 * application has Spring Security and names the authority for it
 * ({@code easyssf.transmitter.administration.manage-authority}). Without the property,
 * and without an {@link SsfTransmitterAuthorizer} bean of the application, everything is
 * allowed to whoever reaches the beans.
 */
@AutoConfiguration(before = SsfTransmitterAutoConfiguration.class)
@ConditionalOnClass({ SsfTransmitterAuthorizer.class, SecurityContextHolder.class })
@EnableConfigurationProperties(SsfTransmitterProperties.class)
public final class SsfTransmitterAdministrationSecurityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(SsfTransmitterAuthorizer.class)
    @ConditionalOnProperty("easyssf.transmitter.administration.manage-authority")
    AuthoritySsfTransmitterAuthorizer ssfTransmitterAuthorizer(SsfTransmitterProperties properties) {
        SsfTransmitterProperties.Administration administration = properties.getAdministration();
        return new AuthoritySsfTransmitterAuthorizer(administration.getReadAuthority(),
                administration.getManageAuthority());
    }

}
