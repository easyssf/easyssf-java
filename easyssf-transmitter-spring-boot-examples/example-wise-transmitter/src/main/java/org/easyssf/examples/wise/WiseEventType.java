package org.easyssf.examples.wise;

import java.util.List;

import org.easyssf.core.event.SsfEventFamily;

/**
 * The event types of the OpenID WISE profile (draft), each with what it is about and the
 * members its payload has to have. easyssf has no such list, as the profile is a draft:
 * this one is the application's, next to the aliases in {@code application.yaml}, and the
 * two are what changes when the draft does.
 *
 * <p>
 * Every event has an {@code event_timestamp} as well (WISE, "Common Mandatory Claims"),
 * which {@link WorkloadEvents} adds.
 */
enum WiseEventType {

    // Workload credential lifecycle

    CREDENTIAL_ISSUED("credential-issued", Scope.WORKLOAD, "credential_type"),

    CREDENTIAL_ROTATED("credential-rotated", Scope.WORKLOAD, "credential_type"),

    CREDENTIAL_REVOKED("credential-revoked", Scope.WORKLOAD, "credential_type"),

    CREDENTIAL_COMPROMISED("credential-compromised", Scope.WORKLOAD, "credential_type"),

    CREDENTIAL_RENEWAL_FAILURE("credential-renewal-failure", Scope.WORKLOAD, "credential_type"),

    // Workload lifecycle

    WORKLOAD_DISABLED("workload-disabled", Scope.WORKLOAD),

    WORKLOAD_ENABLED("workload-enabled", Scope.WORKLOAD),

    WORKLOAD_DEGRADED("workload-degraded", Scope.WORKLOAD, "trust_level"),

    WORKLOAD_RESTORED("workload-restored", Scope.WORKLOAD),

    WORKLOAD_PURGED("workload-purged", Scope.WORKLOAD),

    // Trust and federation, about the trust domain as a whole

    TRUST_ANCHOR_ADDED("trust-anchor-added", Scope.TRUST_DOMAIN, "anchor_type", "trust_domain"),

    TRUST_ANCHOR_ROTATED("trust-anchor-rotated", Scope.TRUST_DOMAIN, "anchor_type", "trust_domain"),

    TRUST_ANCHOR_REVOKED("trust-anchor-revoked", Scope.TRUST_DOMAIN, "anchor_type", "trust_domain"),

    TRUST_DOMAIN_FEDERATION_ESTABLISHED("trust-domain-federation-established", Scope.TRUST_DOMAIN, "trust_domain"),

    TRUST_DOMAIN_FEDERATION_UPDATED("trust-domain-federation-updated", Scope.TRUST_DOMAIN, "trust_domain"),

    TRUST_DOMAIN_FEDERATION_REVOKED("trust-domain-federation-revoked", Scope.TRUST_DOMAIN, "trust_domain"),

    // Policy and posture evaluation; the policies are about the trust domain

    ISSUANCE_POLICY_CHANGED("issuance-policy-changed", Scope.TRUST_DOMAIN),

    POSTURE_EVALUATION_POLICY_CHANGED("posture-evaluation-policy-changed", Scope.TRUST_DOMAIN),

    VALIDATION_POLICY_CHANGED("validation-policy-changed", Scope.TRUST_DOMAIN),

    POSTURE_EVALUATION_FAILED("posture-evaluation-failed", Scope.WORKLOAD),

    POSTURE_EVALUATION_SUCCEEDED("posture-evaluation-succeeded", Scope.WORKLOAD),

    // Runtime posture

    WORKLOAD_BASELINE_CHANGED("workload-baseline-changed", Scope.WORKLOAD),

    WORKLOAD_COMPROMISED("workload-compromised", Scope.WORKLOAD),

    ANOMALOUS_BEHAVIOR_DETECTED("anomalous-behavior-detected", Scope.WORKLOAD),

    // Supply chain

    WORKLOAD_PROVENANCE_CHANGED("workload-provenance-changed", Scope.WORKLOAD, "change_type"),

    WORKLOAD_VULNERABILITY_STATUS_CHANGED("workload-vulnerability-status-changed", Scope.WORKLOAD, "vulnerability_id",
            "status");

    /**
     * What an event is about, which is the subject of its SET.
     */
    enum Scope {

        /** a workload, by its Workload Identifier (WISE, "URI Format") */
        WORKLOAD,

        /** the trust domain as a whole, by its origin (WISE, "Trust Domain Subject") */
        TRUST_DOMAIN

    }

    private final String name;

    private final Scope scope;

    private final List<String> required;

    WiseEventType(String name, Scope scope, String... required) {
        this.name = name;
        this.scope = scope;
        this.required = List.of(required);
    }

    /**
     * @return the name of the event type in the profile, {@code workload-disabled}, which
     * is the end of its URI
     */
    String eventName() {
        return this.name;
    }

    /**
     * @return the alias the event type has as one of the family {@code wise} of
     * {@code application.yaml}: {@code WiseWorkloadDisabled}
     */
    String alias() {
        return SsfEventFamily.named("wise").aliasOf(this.name);
    }

    Scope scope() {
        return this.scope;
    }

    /**
     * @return the members the payload has to have, besides {@code event_timestamp}
     */
    List<String> required() {
        return this.required;
    }

    /**
     * @param name the name of an event type in the profile
     * @return the event type, {@code null} if the profile has none of that name
     */
    static WiseEventType named(String name) {
        for (WiseEventType type : values()) {
            if (type.name.equals(name)) {
                return type;
            }
        }
        return null;
    }

}
