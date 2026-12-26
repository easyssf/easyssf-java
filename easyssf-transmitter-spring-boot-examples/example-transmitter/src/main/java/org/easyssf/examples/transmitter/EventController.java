package org.easyssf.examples.transmitter;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.event.SsfInitiatingEntity;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.transmitter.SsfTransmitter;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What happens to the users of the application. It is open to everybody: this is a demo,
 * an application would publish from where it ends sessions and changes credentials.
 */
@RestController
class EventController {

    private final SsfTransmitter transmitter;

    EventController(SsfTransmitter transmitter) {
        this.transmitter = transmitter;
    }

    /**
     * All sessions of a user are ended: every stream that asked for the event and follows
     * the user gets a SET (CAEP 1.0, section 3.1).
     */
    @PostMapping("/users/{user}/revoke-sessions")
    Map<String, Object> revokeSessions(@PathVariable String user) {
        return publish(user,
                SsfCaepEvent.builder(SsfEventTypes.CAEP_SESSION_REVOKED)
                    .eventTimestamp(Instant.now())
                    .initiatingEntity(SsfInitiatingEntity.ADMIN)
                    .reasonAdmin("en", "Sessions ended by an administrator")
                    .build());
    }

    /**
     * The password of a user was changed (CAEP 1.0, section 3.3).
     */
    @PostMapping("/users/{user}/change-password")
    Map<String, Object> changePassword(@PathVariable String user) {
        return publish(user,
                SsfCaepEvent.builder(SsfEventTypes.CAEP_CREDENTIAL_CHANGE)
                    .eventTimestamp(Instant.now())
                    .credentialType("password")
                    .changeType("update")
                    .initiatingEntity(SsfInitiatingEntity.USER)
                    .build());
    }

    private Map<String, Object> publish(String user, SsfCaepEvent event) {
        // one SET for each stream that gets the event; none if no stream wants it
        List<String> sets = this.transmitter.publish(event, SsfSubject.issSub(this.transmitter.getIssuer(), user));
        return Map.of("user", user, "event", event.eventType(), "sets", sets);
    }

}
