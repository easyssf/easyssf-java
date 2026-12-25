package org.easyssf.examples.authorizationserver;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A Spring Authorization Server that is an SSF transmitter as well. The transmitter
 * starter adds the transmitter metadata, the stream management API and the delivery of
 * SETs; the application says when something happened: {@link SecurityEvents}.
 */
@SpringBootApplication
public class ExampleAuthorizationServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(ExampleAuthorizationServerApplication.class, args);
    }

}
