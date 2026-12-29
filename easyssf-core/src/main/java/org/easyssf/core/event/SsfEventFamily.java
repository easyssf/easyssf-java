package org.easyssf.core.event;

/**
 * The specifications the event types of {@link SsfEventTypes} come from. A family is
 * known by the namespace of its event types, so a later event type of a specification is
 * of its family before easyssf has a constant for it.
 */
public enum SsfEventFamily {

    /**
     * The events about a stream itself (SSF 1.0, section 8.1.4 and 8.1.5): verification
     * and stream updated. A receiver does not ask for them and a transmitter does not
     * list them as supported.
     */
    SSF("https://schemas.openid.net/secevent/ssf/event-type/"),

    /**
     * The events of the Continuous Access Evaluation Profile (CAEP 1.0).
     */
    CAEP("https://schemas.openid.net/secevent/caep/event-type/"),

    /**
     * The events of the Risk Incident Sharing and Coordination Profile (RISC 1.0).
     */
    RISC("https://schemas.openid.net/secevent/risc/event-type/"),

    /**
     * SCIM Events (RFC 9967).
     */
    SCIM("urn:ietf:params:scim:event:"),

    /**
     * The events of the Workload Identity Shared Events profile (OpenID WISE 1.0, section
     * "Event Types"), which is a draft: workload credentials, workloads, trust anchors
     * and federations, policies and posture. easyssf has no constants and no aliases for
     * them yet, as their names may change; an application registers the ones it uses with
     * {@link SsfEventTypes#registerAlias}.
     */
    WISE("https://schemas.openid.net/secevent/wise/event-type/");

    private final String namespace;

    SsfEventFamily(String namespace) {
        this.namespace = namespace;
    }

    /**
     * What the event type URIs of the family begin with.
     */
    public String namespace() {
        return this.namespace;
    }

    /**
     * @param eventTypeUri an event type URI
     * @return the family whose namespace the URI is in, {@code null} if it is in none,
     * which includes {@code null}
     */
    public static SsfEventFamily of(String eventTypeUri) {
        if (eventTypeUri != null) {
            for (SsfEventFamily family : values()) {
                if (eventTypeUri.startsWith(family.namespace)) {
                    return family;
                }
            }
        }
        return null;
    }

}
