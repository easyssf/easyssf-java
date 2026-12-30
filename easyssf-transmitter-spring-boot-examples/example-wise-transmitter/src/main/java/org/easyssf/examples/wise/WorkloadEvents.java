package org.easyssf.examples.wise;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.easyssf.core.event.SsfGenericEvent;
import org.easyssf.core.event.SsfInitiatingEntity;
import org.easyssf.core.event.SsfSubject;
import org.easyssf.transmitter.SsfPublication;
import org.easyssf.transmitter.SsfTransmitter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * What happens to the workloads of the trust domain, as events of the OpenID WISE profile
 * (draft). It is open to everybody: this is a demo, a trust domain authority would
 * publish from where it disables workloads, revokes credentials and rotates its keys.
 *
 * <p>
 * The event types are named by the aliases they have as event types of the family in
 * {@code application.yaml}, and {@link WiseEventType} says what each is about. easyssf
 * has no model of events of a draft: they are built member by member, with the names the
 * profile has for the members.
 */
@RestController
class WorkloadEvents {

    private final SsfTransmitter transmitter;

    private final String trustDomain;

    WorkloadEvents(SsfTransmitter transmitter, @Value("${example.trust-domain}") String trustDomain) {
        this.transmitter = transmitter;
        this.trustDomain = trustDomain;
    }

    /**
     * A workload is disabled, and its credential is revoked with it: two events of
     * different types that have one cause, which their SETs say with the same {@code txn}
     * (WISE, "Correlating Related Events").
     * @param reason why: {@code compromise}, {@code policy_violation},
     * {@code administrative} or {@code maintenance}
     */
    @PostMapping("/workloads/{workload}/disable")
    Map<String, Object> disable(@PathVariable String workload,
            @RequestParam(defaultValue = "administrative") String reason) {
        String txn = UUID.randomUUID().toString();
        SsfSubject subject = subject(WiseEventType.WORKLOAD_DISABLED, workload, Map.of());
        List<String> sets = new ArrayList<>();

        SsfGenericEvent disabled = SsfGenericEvent.builder(WiseEventType.WORKLOAD_DISABLED.alias())
            .eventTimestamp(Instant.now())
            .initiatingEntity(SsfInitiatingEntity.ADMIN)
            .member("reason", reason)
            .build();
        sets.addAll(this.transmitter.publish(SsfPublication.builder(disabled, subject).transactionId(txn).build()));

        // "the resulting credential cancellation is signaled separately through
        // accompanying credential-revoked events" (WISE, workload-disabled)
        SsfGenericEvent revoked = SsfGenericEvent.builder(WiseEventType.CREDENTIAL_REVOKED.alias())
            .eventTimestamp(Instant.now())
            .member("credential_type", "wit")
            .member("credential_id", "jti:" + workload + "-wit")
            .member("reason", reason.equals("compromise") ? "compromise" : "cessation")
            .build();
        sets.addAll(this.transmitter.publish(SsfPublication.builder(revoked, subject).transactionId(txn).build()));

        return Map.of("subject", subject.raw(), "txn", txn, "sets", sets);
    }

    /**
     * Any event of the profile, by its name: {@code POST /events/credential-rotated}.
     * @param event the name of the event type, as the profile has it
     * @param workload the workload the event is about, for an event about a workload; an
     * event about the trust domain needs none
     * @param txn what the SET has in common with others of the same cause, if any
     * @param payload the members of the event as the profile names them; the time of the
     * event is added
     */
    @PostMapping("/events/{event}")
    Map<String, Object> publish(@PathVariable String event, @RequestParam(required = false) String workload,
            @RequestParam(required = false) String txn, @RequestBody(required = false) Map<String, Object> payload) {
        WiseEventType type = WiseEventType.named(event);
        if (type == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "The WISE profile has no event " + event);
        }
        if (type.scope() == WiseEventType.Scope.WORKLOAD && (workload == null || workload.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    event + " is about a workload: name it with ?workload=");
        }
        Map<String, Object> members = (payload != null) ? payload : Map.of();
        List<String> missing = type.required().stream().filter((member) -> members.get(member) == null).toList();
        if (!missing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, event + " needs " + missing);
        }
        // every WISE event says when it happened, in seconds (WISE, "Common Mandatory
        // Claims"): a member of the event, which is not the iat of its SET
        SsfGenericEvent published = SsfGenericEvent.builder(type.alias())
            .eventTimestamp(Instant.now())
            .members(members)
            .build();
        SsfSubject subject = subject(type, workload, members);
        SsfPublication.Builder publication = SsfPublication.builder(published, subject);
        if (txn != null && !txn.isBlank()) {
            publication.transactionId(txn);
        }
        // one SET for each stream that asked for the event and follows the subject
        List<String> sets = this.transmitter.publish(publication.build());
        return Map.of("event", type.alias(), "subject", subject.raw(), "sets", sets);
    }

    /**
     * The subject of an event, in the {@code uri} format: a workload by its Workload
     * Identifier, a URI with the trust domain as its authority (WISE, "URI Format"), and
     * a trust domain by its origin, without a path (WISE, "Trust Domain Subject"). That
     * is the trust domain the event names, another one where a federation with it begins
     * or ends, and the one of this authority where the event names none. A deployment
     * with SPIFFE writes
     * {@code spiffe://trust.example.com/ns/production/sa/payment-service} for a workload.
     */
    private SsfSubject subject(WiseEventType type, String workload, Map<String, Object> payload) {
        if (type.scope() == WiseEventType.Scope.TRUST_DOMAIN) {
            Object named = payload.get("trust_domain");
            return SsfSubject.uri("wimse://" + ((named instanceof String domain) ? domain : this.trustDomain));
        }
        return SsfSubject.uri("wimse://" + this.trustDomain + "/workload/" + workload);
    }

}
