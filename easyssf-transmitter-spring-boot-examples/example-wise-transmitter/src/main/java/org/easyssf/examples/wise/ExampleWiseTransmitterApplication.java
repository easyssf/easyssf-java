package org.easyssf.examples.wise;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A trust domain authority that tells its relying parties what happens to its workloads,
 * with the events of the OpenID WISE profile, which is a draft. The transmitter is the
 * one of {@code easyssf-transmitter-spring-boot-starter}; what is of the profile is in
 * {@code application.yaml} and in {@link WorkloadEvents}.
 */
@SpringBootApplication
public class ExampleWiseTransmitterApplication {

    public static void main(String[] args) {
        SpringApplication.run(ExampleWiseTransmitterApplication.class, args);
    }

}
