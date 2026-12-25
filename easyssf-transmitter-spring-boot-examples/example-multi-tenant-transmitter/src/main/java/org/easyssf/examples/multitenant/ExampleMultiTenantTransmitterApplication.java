package org.easyssf.examples.multitenant;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * An application with tenants, each of which is an SSF transmitter of its own: an issuer
 * below a path of its own, a signing key, receivers. The tenants are no beans and no
 * configuration; they come and go while the application runs, and the transmitter starter
 * asks the {@link TenantDirectory} for the one a request is for.
 */
@SpringBootApplication
public class ExampleMultiTenantTransmitterApplication {

    public static void main(String[] args) {
        SpringApplication.run(ExampleMultiTenantTransmitterApplication.class, args);
    }

}
