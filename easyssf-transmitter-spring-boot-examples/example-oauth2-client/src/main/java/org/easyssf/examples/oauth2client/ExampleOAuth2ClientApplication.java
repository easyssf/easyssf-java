package org.easyssf.examples.oauth2client;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A web application that logs users in with the example authorization server (Spring
 * Security OAuth 2.0 Client). The SSF receiver starter adds the push endpoint and ends
 * the local session of a user when the authorization server reports that their session
 * ended or their password changed. There is no SSF code here, only configuration.
 */
@SpringBootApplication
public class ExampleOAuth2ClientApplication {

    public static void main(String[] args) {
        SpringApplication.run(ExampleOAuth2ClientApplication.class, args);
    }

}
