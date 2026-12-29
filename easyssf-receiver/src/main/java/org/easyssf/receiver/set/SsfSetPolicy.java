package org.easyssf.receiver.set;

import org.easyssf.core.event.SsfEventToken;

/**
 * What a receiver demands of a SET beyond what makes it a valid SET of its transmitter:
 * that its events are not older than their kind may be, that an event type comes with the
 * members a profile requires, anything the application decides by the event type, the
 * event family or the transmitter. A {@link NimbusSsfSetVerifier} asks its policies once
 * the signature and the claims of a SET are verified, and a SET that a policy refuses is
 * answered like one that is not valid: it is not handled, not recorded as processed, and
 * a transmitter that pushes it is told the error (RFC 8935, section 2.4).
 *
 * <p>
 * {@link SsfSetMaxAgePolicy} is the policy of the library for the age of a SET.
 */
@FunctionalInterface
public interface SsfSetPolicy {

    /**
     * Checks a SET that was verified.
     * @param eventToken the SET: its issuer, when it was issued, its subject and its
     * events by their types
     * @throws SsfSetVerificationException if the SET is refused, with one of the error
     * codes of RFC 8935, section 2.4; {@link SsfSetVerificationException#INVALID_REQUEST}
     * where no other fits
     */
    void check(SsfEventToken eventToken);

}
