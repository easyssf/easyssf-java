package org.easyssf.transmitter.spring.boot.actuate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.easyssf.transmitter.auth.SsfTransmitterAuthorizer;
import org.easyssf.transmitter.auth.SsfTransmitterOperation;
import org.easyssf.transmitter.outbox.SsfOutboxEntry;
import org.easyssf.transmitter.outbox.SsfOutboxKinds;
import org.easyssf.transmitter.outbox.SsfOutboxStatus;
import org.easyssf.transmitter.outbox.SsfOutboxStore;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.util.Assert;

/**
 * The outbox of the SSF transmitter for whoever operates the application, as the Actuator
 * endpoint {@code easyssfoutbox}: how many SETs are pushed and fetched in which status,
 * the SETs that were given up with the error of their last attempt, and what to do about
 * one of them: try it again or remove it.
 *
 * <p>
 * It shows the outbox of all transmitters of the application, and never a SET itself,
 * which may hold personal data. The error of an attempt is shown as the receiver sent it.
 * Like every Actuator endpoint it is to be exposed to operators only; trying again and
 * removing change the outbox.
 */
@Endpoint(id = "easyssfoutbox")
public class SsfTransmitterOutboxEndpoint {

    /** how many SETs that were given up are listed for each way of delivery */
    static final int MAX_DEAD_LETTERS = 100;

    private final SsfOutboxStore outbox;

    private final SsfTransmitterAuthorizer authorizer;

    public SsfTransmitterOutboxEndpoint(SsfOutboxStore outbox) {
        this(outbox, SsfTransmitterAuthorizer.ALLOW_ALL);
    }

    /**
     * @param outbox the outbox of the transmitters of the application
     * @param authorizer says whether the caller may do an operation, on top of what the
     * application lets reach the Actuator: asked with no issuer for the outbox as a
     * whole, and with the issuer, the receiver and the stream of an entry for one entry
     */
    public SsfTransmitterOutboxEndpoint(SsfOutboxStore outbox, SsfTransmitterAuthorizer authorizer) {
        Assert.notNull(outbox, "outbox must not be null");
        Assert.notNull(authorizer, "authorizer must not be null");
        this.outbox = outbox;
        this.authorizer = authorizer;
    }

    /**
     * @return for {@code push} and {@code poll}: the counts by status, and the oldest
     * SETs that were given up
     */
    @ReadOperation
    public Map<String, Object> outbox() {
        this.authorizer.check(SsfTransmitterOperation.OUTBOX_READ, SsfTransmitterAuthorizer.Context.of(null));
        Map<String, Object> outbox = new LinkedHashMap<>();
        outbox.put("push", describe(SsfOutboxKinds.PUSH));
        outbox.put("poll", describe(SsfOutboxKinds.POLL));
        return outbox;
    }

    /**
     * @param id the identifier of an entry
     * @return the entry without its SET, {@code null} (404) if there is none
     */
    @ReadOperation
    public Map<String, Object> entry(@Selector String id) {
        SsfOutboxEntry entry = this.outbox.find(id).orElse(null);
        check(SsfTransmitterOperation.OUTBOX_READ, entry);
        return (entry != null) ? describe(entry) : null;
    }

    /**
     * Before the answer: whoever may not does not learn whether the entry is there.
     */
    private void check(SsfTransmitterOperation operation, SsfOutboxEntry entry) {
        this.authorizer.check(operation,
                (entry != null) ? new SsfTransmitterAuthorizer.Context(entry.issuer(), entry.container(), entry.owner())
                        : SsfTransmitterAuthorizer.Context.of(null));
    }

    /**
     * Queues an entry anew that was given up or delivered: it is tried again with all its
     * attempts.
     * @param id the identifier of the entry
     * @return the entry as it is now, {@code null} (404) if there is none
     */
    @WriteOperation
    public Map<String, Object> retry(@Selector String id) {
        SsfOutboxEntry entry = this.outbox.find(id).orElse(null);
        check(SsfTransmitterOperation.OUTBOX_RETRY, entry);
        if (entry == null) {
            return null;
        }
        this.outbox.requeue(entry.kind(), List.of(id));
        return this.outbox.find(id).map(SsfTransmitterOutboxEndpoint::describe).orElse(null);
    }

    /**
     * Removes an entry for good.
     * @param id the identifier of the entry
     * @return the entry as it was, {@code null} (404) if there was none
     */
    @DeleteOperation
    public Map<String, Object> delete(@Selector String id) {
        SsfOutboxEntry entry = this.outbox.find(id).orElse(null);
        check(SsfTransmitterOperation.OUTBOX_DELETE, entry);
        if (entry == null) {
            return null;
        }
        this.outbox.delete(entry.kind(), List.of(id));
        return describe(entry);
    }

    private Map<String, Object> describe(String kind) {
        Map<SsfOutboxStatus, Long> counted = this.outbox.countByStatus(kind, null);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (SsfOutboxStatus status : SsfOutboxStatus.values()) {
            counts.put(status.name().toLowerCase(Locale.ROOT), counted.getOrDefault(status, 0L));
        }
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("counts", counts);
        described.put("deadLetters",
                this.outbox.findByStatus(kind, null, SsfOutboxStatus.DEAD_LETTER, MAX_DEAD_LETTERS)
                    .stream()
                    .map(SsfTransmitterOutboxEndpoint::describe)
                    .toList());
        return described;
    }

    private static Map<String, Object> describe(SsfOutboxEntry entry) {
        Map<String, Object> described = new LinkedHashMap<>();
        described.put("id", entry.id());
        described.put("delivery", SsfOutboxKinds.PUSH.equals(entry.kind()) ? "push" : "poll");
        described.put("transmitter", entry.issuer());
        described.put("receiver", entry.container());
        described.put("stream", entry.owner());
        described.put("jti", entry.correlationId());
        described.put("eventType", entry.type());
        described.put("status", entry.status().name().toLowerCase(Locale.ROOT));
        described.put("attempts", entry.attempts());
        described.put("lastError", entry.lastError());
        described.put("createdAt", entry.createdAt());
        described.put("nextAttemptAt", entry.nextAttemptAt());
        described.put("settledAt", entry.settledAt());
        described.put("deadLetterCause", entry.deadLetterCause());
        return described;
    }

}
