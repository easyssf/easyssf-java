package org.easyssf.examples.multitenant;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.easyssf.core.caep.SsfCaepEvent;
import org.easyssf.core.subject.SsfSubject;
import org.easyssf.core.subject.SsfSubjectIdentifiers;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the operator of the application does with its tenants, and what happens to the
 * users of a tenant. It is open to everybody: this is a demo, an application would put it
 * behind its own security.
 */
@RestController
@RequestMapping("/admin/tenants")
class TenantController {

    private final TenantDirectory tenants;

    TenantController(TenantDirectory tenants) {
        this.tenants = tenants;
    }

    @GetMapping
    List<Map<String, Object>> list() {
        return this.tenants.all().stream().map((tenant) -> describe(tenant, false)).toList();
    }

    /**
     * Adds a tenant while the application runs. The answer has the token of its receiver,
     * which is shown this once.
     */
    @PostMapping("/{name}")
    ResponseEntity<Map<String, Object>> add(@PathVariable String name) {
        Tenant tenant = this.tenants.add(name, UUID.randomUUID().toString());
        return ResponseEntity.status(HttpStatus.CREATED).body(describe(tenant, true));
    }

    @DeleteMapping("/{name}")
    ResponseEntity<Void> remove(@PathVariable String name) {
        return this.tenants.remove(name).isPresent() ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }

    /**
     * All sessions of a user of the tenant are ended: the transmitter of that tenant, and
     * of no other, tells its receivers (CAEP 1.0, section 3.1).
     */
    @PostMapping("/{name}/users/{user}/revoke-sessions")
    ResponseEntity<Map<String, Object>> revokeSessions(@PathVariable String name, @PathVariable String user) {
        return this.tenants.find(name).map((tenant) -> {
            // one SET for each stream of the tenant that gets the event
            List<String> sets = tenant.transmitter()
                .publish(
                        SsfCaepEvent.of("CaepSessionRevoked",
                                Map.of("event_timestamp", Instant.now().getEpochSecond(), "initiating_entity", "admin",
                                        "reason_admin", Map.of("en", "Sessions ended by the operator of " + name))),
                        SsfSubject.from(SsfSubjectIdentifiers.issSub(tenant.issuer(), user)));
            return ResponseEntity.ok(Map.<String, Object>of("tenant", name, "user", user, "sets", sets));
        }).orElseGet(() -> ResponseEntity.notFound().build());
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, Object>> conflict(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
    }

    private static Map<String, Object> describe(Tenant tenant, boolean withToken) {
        Map<String, Object> description = new LinkedHashMap<>();
        description.put("name", tenant.name());
        description.put("issuer", tenant.issuer());
        description.put("ssf_configuration",
                tenant.issuer().replaceFirst("(https?://[^/]+)(/.*)", "$1/.well-known/ssf-configuration$2"));
        description.put("streams", tenant.transmitter().streamReaderService().getStreams(Tenant.RECEIVER).size());
        if (withToken) {
            description.put("receiver_token", tenant.receiverToken());
        }
        return description;
    }

}
