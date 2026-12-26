package org.easyssf.examples.relay;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A web application that is a receiver and a transmitter at once. It logs users in with
 * an identity provider and receives its security events, as {@code example-oauth2-client}
 * does; and it is a transmitter for the services behind it, which hear from it what it
 * heard. The two starters and their properties make it both; the only SSF code is the
 * {@link EventRelay}, which says what is passed on.
 */
@SpringBootApplication
public class ExampleRelayApplication {

    public static void main(String[] args) {
        SpringApplication.run(ExampleRelayApplication.class, args);
    }

}
