package org.easyssf.examples.authorizationserver;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfInitiatingEntity;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.easyssf.transmitter.SsfTransmitter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.session.HttpSessionDestroyedEvent;
import org.springframework.stereotype.Component;

/**
 * Tells the receivers what happens to the users of the authorization server. This is the
 * SSF code of the application: when to publish which event about whom. Signing, the
 * streams of the receivers and the delivery are the transmitter's.
 *
 * <p>
 * The subjects are named as the ID tokens name them, so that a client finds the session
 * it has for them: the user by {@code iss} and {@code sub}, the session by {@code sid}.
 */
@Component
class SecurityEvents {

    private static final Logger logger = LoggerFactory.getLogger(SecurityEvents.class);

    private final SsfTransmitter transmitter;

    SecurityEvents(SsfTransmitter transmitter) {
        this.transmitter = transmitter;
    }

    /**
     * A session of the authorization server ended: the user logged out here, a client
     * logged them out (OpenID Connect RP-Initiated Logout), or the session timed out.
     * CAEP 1.0, section 3.1: session-revoked.
     */
    @EventListener
    void sessionEnded(HttpSessionDestroyedEvent event) {
        for (SecurityContext context : event.getSecurityContexts()) {
            Authentication authentication = context.getAuthentication();
            if (authentication == null || authentication instanceof AnonymousAuthenticationToken) {
                continue;
            }
            SsfSubject subject = SsfSubject.complex(user(authentication.getName()),
                    SsfSubjectIdentifiers.opaque(sid(event.getId())));
            publish(SsfCaepEvent.builder(SsfEventTypes.CAEP_SESSION_REVOKED)
                .eventTimestamp(Instant.now())
                .reasonAdmin("en", "The session at the authorization server ended")
                .build(), subject);
        }
    }

    /**
     * A user changed their password: every session that started with the old one is to
     * end. CAEP 1.0, section 3.3: credential-change.
     */
    void passwordChanged(String username) {
        publish(SsfCaepEvent.builder(SsfEventTypes.CAEP_CREDENTIAL_CHANGE)
            .eventTimestamp(Instant.now())
            .credentialType("password")
            .changeType("update")
            .initiatingEntity(SsfInitiatingEntity.USER)
            .build(), SsfSubject.issSub(this.transmitter.getIssuer(), username));
    }

    private void publish(SsfCaepEvent event, SsfSubject subject) {
        logger.info("Publishing {} for {}: {} stream(s)", event.eventType(), subject,
                this.transmitter.publish(event, subject).size());
    }

    private Map<String, Object> user(String username) {
        return SsfSubjectIdentifiers.issSub(this.transmitter.getIssuer(), username);
    }

    /**
     * The {@code sid} claim the authorization server puts into the ID tokens of a
     * session: the SHA-256 hash of the identifier of the session, base64url encoded (see
     * its {@code OAuth2AuthorizationCodeAuthenticationProvider}).
     */
    static String sid(String sessionId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(sessionId.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

}
