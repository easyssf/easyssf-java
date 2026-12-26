package org.easyssf.examples.relay;

import java.util.List;

import org.easyssf.core.event.SsfEventTypes;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.receiver.event.SsfEventContext;
import org.easyssf.receiver.event.SsfEventHandler;
import org.easyssf.transmitter.SsfTransmitter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Passes on what the application hears from its identity provider: every event of a SET
 * that was verified is published again by the transmitter of the application, for the
 * streams of the services behind it, if it is of a type that transmitter supports.
 *
 * <p>
 * The SET a service gets is a new one. Its issuer is this application, it is signed with
 * the key of this application and has a {@code jti} of its own; the service trusts the
 * application, and need not know the identity provider as a transmitter. The event and
 * its subject are the ones of the identity provider: the services know a user by the
 * {@code iss} and {@code sub} of the access tokens the application calls them with, which
 * is what the subject of the event names. An application whose services know users in
 * another way maps the subject here, or with an {@code SsfSubjectMapper} for each of
 * them.
 *
 * <p>
 * Like every handler it may be called twice for one SET, when another handler failed and
 * the identity provider delivered the SET again. So it publishes under the idempotency
 * key of the SET it received, its issuer and {@code jti}: the transmitter makes the same
 * SET of it for a service both times, and the service gets it once.
 */
@Component
class EventRelay implements SsfEventHandler {

    private static final Logger logger = LoggerFactory.getLogger(EventRelay.class);

    private final SsfTransmitter transmitter;

    EventRelay(SsfTransmitter transmitter) {
        this.transmitter = transmitter;
    }

    @Override
    public void handle(SsfEventContext eventContext) {
        for (String eventType : eventContext.eventTypes()) {
            if (!this.transmitter.getSettings().eventsSupported().contains(eventType)) {
                continue;
            }
            SsfSubject subject = eventContext.subjectFor(eventType);
            // one SET for each stream that wants the event; none if no service asked for
            // it
            List<String> sets = this.transmitter.publish(eventType, subject, eventContext.eventFor(eventType),
                    eventContext.idempotencyKey());
            logger.info("{} of SET {} passed on as {} SET(s) {}", SsfEventTypes.aliasOf(eventType),
                    eventContext.eventToken().jti(), sets.size(), sets);
        }
    }

}
