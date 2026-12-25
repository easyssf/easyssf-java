package org.easyssf.examples.transmitter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * An application that is an SSF transmitter and nothing else. The starter and the
 * properties under {@code easyssf.transmitter} make it one; the only code is the
 * {@link EventController}, which stands for whatever in an application knows that
 * something happened to a user.
 */
@SpringBootApplication
public class ExampleTransmitterApplication {

    public static void main(String[] args) {
        SpringApplication.run(ExampleTransmitterApplication.class, args);
    }

}
