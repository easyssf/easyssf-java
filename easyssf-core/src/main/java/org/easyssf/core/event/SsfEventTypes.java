package org.easyssf.core.event;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import org.easyssf.core.support.SsfAssert;

/**
 * Event type URIs defined by OpenID SSF, CAEP and RISC, and by SCIM Events (RFC 9967),
 * together with short aliases (for example {@code CaepSessionRevoked}) that can be used
 * wherever an event type is expected. The event types of an application, and those of a
 * profile that is still a draft, OpenID WISE for instance, have no constants or aliases
 * here: an application {@link #registerAlias registers} the ones it uses, and their
 * {@link SsfEventFamily#register(String, String) family} if it wants to name them
 * together.
 */
public final class SsfEventTypes {

    private static final String SSF = SsfEventFamily.SSF.namespace();

    private static final String CAEP = SsfEventFamily.CAEP.namespace();

    private static final String RISC = SsfEventFamily.RISC.namespace();

    private static final String SCIM = SsfEventFamily.SCIM.namespace();

    public static final String SSF_STREAM_VERIFICATION = SSF + "verification";

    public static final String SSF_STREAM_UPDATED = SSF + "stream-updated";

    public static final String CAEP_SESSION_REVOKED = CAEP + "session-revoked";

    public static final String CAEP_TOKEN_CLAIMS_CHANGE = CAEP + "token-claims-change";

    public static final String CAEP_CREDENTIAL_CHANGE = CAEP + "credential-change";

    public static final String CAEP_ASSURANCE_LEVEL_CHANGE = CAEP + "assurance-level-change";

    public static final String CAEP_DEVICE_COMPLIANCE_CHANGE = CAEP + "device-compliance-change";

    public static final String CAEP_SESSION_ESTABLISHED = CAEP + "session-established";

    public static final String CAEP_SESSION_PRESENTED = CAEP + "session-presented";

    public static final String CAEP_RISK_LEVEL_CHANGE = CAEP + "risk-level-change";

    public static final String RISC_ACCOUNT_CREDENTIAL_CHANGE_REQUIRED = RISC + "account-credential-change-required";

    public static final String RISC_ACCOUNT_PURGED = RISC + "account-purged";

    public static final String RISC_ACCOUNT_DISABLED = RISC + "account-disabled";

    public static final String RISC_ACCOUNT_ENABLED = RISC + "account-enabled";

    public static final String RISC_IDENTIFIER_CHANGED = RISC + "identifier-changed";

    public static final String RISC_IDENTIFIER_RECYCLED = RISC + "identifier-recycled";

    public static final String RISC_CREDENTIAL_COMPROMISE = RISC + "credential-compromise";

    public static final String RISC_OPT_IN = RISC + "opt-in";

    public static final String RISC_OPT_OUT_INITIATED = RISC + "opt-out-initiated";

    public static final String RISC_OPT_OUT_CANCELLED = RISC + "opt-out-cancelled";

    public static final String RISC_OPT_OUT_EFFECTIVE = RISC + "opt-out-effective";

    public static final String RISC_RECOVERY_ACTIVATED = RISC + "recovery-activated";

    public static final String RISC_RECOVERY_INFORMATION_CHANGED = RISC + "recovery-information-changed";

    /**
     * RISC 1.0, section 2.11: all sessions of the account were revoked. Deprecated by
     * RISC in favour of {@link #CAEP_SESSION_REVOKED}, but still emitted by some
     * transmitters.
     */
    public static final String RISC_SESSIONS_REVOKED = RISC + "sessions-revoked";

    /**
     * SCIM Events (RFC 9967, section 2.3.1): the resource was added to the event feed.
     */
    public static final String SCIM_FEED_ADD = SCIM + "feed:add";

    /**
     * SCIM Events (RFC 9967, section 2.3.2): the resource was removed from the event
     * feed.
     */
    public static final String SCIM_FEED_REMOVE = SCIM + "feed:remove";

    /**
     * SCIM Events (RFC 9967, section 2.4.1): a resource was created, the payload lists
     * the {@code attributes} set.
     */
    public static final String SCIM_PROV_CREATE_NOTICE = SCIM + "prov:create:notice";

    /**
     * SCIM Events (RFC 9967, section 2.4.1): a resource was created, the payload carries
     * its representation as {@code data}.
     */
    public static final String SCIM_PROV_CREATE_FULL = SCIM + "prov:create:full";

    /**
     * SCIM Events (RFC 9967, section 2.4.2): a resource was modified with SCIM PATCH, the
     * payload lists the {@code attributes} modified.
     */
    public static final String SCIM_PROV_PATCH_NOTICE = SCIM + "prov:patch:notice";

    /**
     * SCIM Events (RFC 9967, section 2.4.2): a resource was modified with SCIM PATCH, the
     * payload carries the patch operations as {@code data}.
     */
    public static final String SCIM_PROV_PATCH_FULL = SCIM + "prov:patch:full";

    /**
     * SCIM Events (RFC 9967, section 2.4.3): a resource was replaced with SCIM PUT, the
     * payload lists the {@code attributes} modified.
     */
    public static final String SCIM_PROV_PUT_NOTICE = SCIM + "prov:put:notice";

    /**
     * SCIM Events (RFC 9967, section 2.4.3): a resource was replaced with SCIM PUT, the
     * payload carries the new representation as {@code data}.
     */
    public static final String SCIM_PROV_PUT_FULL = SCIM + "prov:put:full";

    /**
     * SCIM Events (RFC 9967, section 2.4.4): the resource was deleted.
     */
    public static final String SCIM_PROV_DELETE = SCIM + "prov:delete";

    /**
     * SCIM Events (RFC 9967, section 2.4.5): the resource was activated.
     */
    public static final String SCIM_PROV_ACTIVATE = SCIM + "prov:activate";

    /**
     * SCIM Events (RFC 9967, section 2.4.6): the resource was deactivated, typically its
     * user may no longer have an active session.
     */
    public static final String SCIM_PROV_DEACTIVATE = SCIM + "prov:deactivate";

    /**
     * SCIM Events (RFC 9967, section 2.5.1.3): an asynchronous SCIM request completed.
     */
    public static final String SCIM_MISC_ASYNC_RESPONSE = SCIM + "misc:asyncresp";

    private static final Map<String, String> URI_BY_ALIAS = new ConcurrentHashMap<>();

    private static final Map<String, String> ALIAS_BY_URI = new ConcurrentHashMap<>();

    /**
     * The event types easyssf has a constant for, in the order they are registered below,
     * which is the order of their specifications. Written by the static block only.
     */
    private static final List<String> BUILT_IN = new ArrayList<>();

    /**
     * An alias is registered by one thread at a time, and not while a family is: the lock
     * is the one of {@link SsfEventFamily}.
     */
    private static final ReentrantLock registration = SsfEventFamily.registration;

    static {
        register("SsfStreamVerification", SSF_STREAM_VERIFICATION);
        register("SsfStreamUpdated", SSF_STREAM_UPDATED);
        register("CaepSessionRevoked", CAEP_SESSION_REVOKED);
        register("CaepTokenClaimsChange", CAEP_TOKEN_CLAIMS_CHANGE);
        register("CaepCredentialChange", CAEP_CREDENTIAL_CHANGE);
        register("CaepAssuranceLevelChange", CAEP_ASSURANCE_LEVEL_CHANGE);
        register("CaepDeviceComplianceChange", CAEP_DEVICE_COMPLIANCE_CHANGE);
        register("CaepSessionEstablished", CAEP_SESSION_ESTABLISHED);
        register("CaepSessionPresented", CAEP_SESSION_PRESENTED);
        register("CaepRiskLevelChange", CAEP_RISK_LEVEL_CHANGE);
        register("RiscAccountCredentialChangeRequired", RISC_ACCOUNT_CREDENTIAL_CHANGE_REQUIRED);
        register("RiscAccountPurged", RISC_ACCOUNT_PURGED);
        register("RiscAccountDisabled", RISC_ACCOUNT_DISABLED);
        register("RiscAccountEnabled", RISC_ACCOUNT_ENABLED);
        register("RiscIdentifierChanged", RISC_IDENTIFIER_CHANGED);
        register("RiscIdentifierRecycled", RISC_IDENTIFIER_RECYCLED);
        register("RiscCredentialCompromise", RISC_CREDENTIAL_COMPROMISE);
        register("RiscOptIn", RISC_OPT_IN);
        register("RiscOptOutInitiated", RISC_OPT_OUT_INITIATED);
        register("RiscOptOutCancelled", RISC_OPT_OUT_CANCELLED);
        register("RiscOptOutEffective", RISC_OPT_OUT_EFFECTIVE);
        register("RiscRecoveryActivated", RISC_RECOVERY_ACTIVATED);
        register("RiscRecoveryInformationChanged", RISC_RECOVERY_INFORMATION_CHANGED);
        register("RiscSessionsRevoked", RISC_SESSIONS_REVOKED);
        register("ScimFeedAdd", SCIM_FEED_ADD);
        register("ScimFeedRemove", SCIM_FEED_REMOVE);
        register("ScimProvCreateNotice", SCIM_PROV_CREATE_NOTICE);
        register("ScimProvCreateFull", SCIM_PROV_CREATE_FULL);
        register("ScimProvPatchNotice", SCIM_PROV_PATCH_NOTICE);
        register("ScimProvPatchFull", SCIM_PROV_PATCH_FULL);
        register("ScimProvPutNotice", SCIM_PROV_PUT_NOTICE);
        register("ScimProvPutFull", SCIM_PROV_PUT_FULL);
        register("ScimProvDelete", SCIM_PROV_DELETE);
        register("ScimProvActivate", SCIM_PROV_ACTIVATE);
        register("ScimProvDeactivate", SCIM_PROV_DEACTIVATE);
        register("ScimMiscAsyncResponse", SCIM_MISC_ASYNC_RESPONSE);
    }

    private SsfEventTypes() {
    }

    private static void register(String alias, String uri) {
        URI_BY_ALIAS.put(alias, uri);
        ALIAS_BY_URI.put(uri, alias);
        BUILT_IN.add(uri);
    }

    /**
     * Registers an alias for an event type URI, for example of a vendor specific event
     * type, so that it can be used wherever an event type is named: in handlers, in the
     * events requested of a stream, in configuration. Aliases are a convenience of
     * easyssf, the URIs stay the canonical names.
     *
     * <p>
     * Aliases do not conflict: an alias cannot be redefined to another URI, neither a
     * built-in one nor one registered before. A URI may have several aliases; the first
     * one registered is the one {@link #aliasOf(String)} returns. Registering a mapping
     * that exists already does nothing.
     * @param alias the alias, a name without {@code :} or {@code /} so that it cannot be
     * mistaken for a URI
     * @param uri the absolute event type URI
     * @throws IllegalArgumentException if the alias or the URI is not well-formed, the
     * alias is already mapped to another URI, or it is the name of an
     * {@link SsfEventFamily event family} in any case
     */
    public static void registerAlias(String alias, String uri) {
        if (alias == null || alias.isBlank() || alias.contains(":") || alias.contains("/")
                || !alias.equals(alias.strip())) {
            throw new IllegalArgumentException(
                    "An event type alias must be a name without ':' or '/' and surrounding whitespace: '" + alias
                            + "'");
        }
        // RFC 8417, section 2.2: an event type is a URI. A text with a colon is not one
        // yet, and the alias would stand for it wherever event types are listed
        if (uri == null || uri.isBlank() || !uri.equals(uri.strip()) || !isAbsoluteUri(uri)) {
            throw new IllegalArgumentException("An event type must be an absolute URI: '" + uri + "'");
        }
        registration.lock();
        try {
            if (SsfEventFamily.named(alias) != null) {
                throw new IllegalArgumentException("The name '" + alias
                        + "' is the one of an event family and cannot be an alias of an event type as well");
            }
            String existing = URI_BY_ALIAS.get(alias);
            if (existing != null && !existing.equals(uri)) {
                throw new IllegalArgumentException(
                        "The event type alias '" + alias + "' is already mapped to " + existing + ", not to " + uri);
            }
            URI_BY_ALIAS.put(alias, uri);
            ALIAS_BY_URI.putIfAbsent(uri, alias);
        }
        finally {
            registration.unlock();
        }
    }

    /**
     * @return whether the name is an alias when the case of its letters is left aside, as
     * {@link #resolveName(String)} finds one
     */
    static boolean isAliasInAnyCase(String name) {
        return URI_BY_ALIAS.keySet().stream().anyMatch((alias) -> alias.equalsIgnoreCase(name));
    }

    /**
     * @return the known aliases and their event type URIs, built-in and registered
     */
    public static Map<String, String> aliases() {
        return Collections.unmodifiableMap(new TreeMap<>(URI_BY_ALIAS));
    }

    /**
     * @return whether the name is a known alias
     */
    public static boolean isAlias(String name) {
        return name != null && URI_BY_ALIAS.containsKey(name);
    }

    /**
     * @param aliasOrUri an event type, as alias or URI
     * @return the specification the event type is of, by its namespace; {@code null} for
     * an event type of none of them, a vendor specific one for example
     */
    public static SsfEventFamily familyOf(String aliasOrUri) {
        return (aliasOrUri != null) ? SsfEventFamily.of(resolve(aliasOrUri)) : null;
    }

    /**
     * The event types of a family that are known by name: of a specification, the ones
     * easyssf has a constant for; of a registered family, the ones an alias was
     * {@link #registerAlias registered} for.
     * @param family the family
     * @return the event type URIs, in the order of the specification, or sorted for a
     * registered family
     */
    public static List<String> eventTypes(SsfEventFamily family) {
        SsfAssert.notNull(family, "family must not be null");
        if (family.isBuiltIn()) {
            return BUILT_IN.stream().filter((eventType) -> SsfEventFamily.of(eventType) == family).toList();
        }
        return URI_BY_ALIAS.values()
            .stream()
            .filter((eventType) -> SsfEventFamily.of(eventType) == family)
            .distinct()
            .sorted()
            .toList();
    }

    /**
     * The event types a stream can deliver: those of CAEP, RISC and SCIM Events that
     * easyssf has a constant for. The events about a stream itself
     * ({@link SsfEventFamily#SSF}) are not among them, as nobody asks for them, and
     * neither is what {@link #registerAlias(String, String)} added: an application that
     * offers event types of its own names them.
     * @return the event type URIs, family by family in the order of their specifications
     */
    public static List<String> eventTypes() {
        return BUILT_IN.stream().filter((eventType) -> !eventType.startsWith(SSF)).toList();
    }

    /**
     * @return whether the event type is in the CAEP namespace
     * ({@code https://schemas.openid.net/secevent/caep/event-type/}), one of the events
     * of CAEP 1.0 or a later one
     */
    public static boolean isCaepEvent(String aliasOrUri) {
        return familyOf(aliasOrUri) == SsfEventFamily.CAEP;
    }

    /**
     * @return whether the event type is in the RISC namespace
     * ({@code https://schemas.openid.net/secevent/risc/event-type/}), one of the events
     * of RISC 1.0 or a later one
     */
    public static boolean isRiscEvent(String aliasOrUri) {
        return familyOf(aliasOrUri) == SsfEventFamily.RISC;
    }

    /**
     * Resolves an alias to its event type URI. Anything that is not a known alias is
     * returned unchanged, so full URIs (including vendor specific ones) pass through.
     */
    public static String resolve(String aliasOrUri) {
        return URI_BY_ALIAS.getOrDefault(aliasOrUri, aliasOrUri);
    }

    /**
     * Resolves what names event types where several are listed, the event types a stream
     * asks for or a transmitter supports: an alias or a URI is the event type it is, as
     * with {@link #resolve(String)}, and the name of an {@link SsfEventFamily event
     * family}, in any case, is all event types of that family that are known by name, see
     * {@link #eventTypes(SsfEventFamily)}. So {@code caep} is every CAEP event type
     * easyssf has a constant for, and the name of a family an application registered is
     * the event types it registered for it.
     *
     * <p>
     * A name that is none of these is refused, and not taken for an event type as
     * {@link #resolve(String)} takes it: an alias that is misspelled would otherwise be
     * requested of a transmitter, or published in the metadata of one, as an event type
     * that is no URI (RFC 8417, section 2.2). An alias is found in any case, as
     * {@link #resolveName(String)} finds it.
     * @param names aliases, URIs and names of families
     * @return the event type URIs, each once, in the order they were named
     * @throws IllegalArgumentException if a name is no event type, alias or family, or if
     * a family is named that has no event types known by name, which would be a list of
     * nothing
     */
    public static List<String> resolveAll(Collection<String> names) {
        SsfAssert.notNull(names, "names must not be null");
        Set<String> resolved = new LinkedHashSet<>();
        for (String name : names) {
            SsfEventFamily family = SsfEventFamily.named(name);
            if (family == null) {
                String eventType = resolveName(name);
                SsfAssert.isTrue(eventType != null, "'" + name + "' is no event type: not the URI of one, no alias "
                        + "and not the name of an event family (" + String.join(", ", SsfEventFamily.names()) + ")");
                resolved.add(eventType);
                continue;
            }
            List<String> ofTheFamily = eventTypes(family);
            SsfAssert.isTrue(!ofTheFamily.isEmpty(), "The event family " + family.name()
                    + " has no event types that are known by name: register them with the family");
            resolved.addAll(ofTheFamily);
        }
        return List.copyOf(resolved);
    }

    /**
     * The event type a configuration names: its URI, its alias, or its alias in another
     * case than it is written in, if only one alias is written that way. A configuration
     * does not always keep the case of a name: the environment variable
     * {@code ..._CAEPSESSIONREVOKED} is the key {@code caepsessionrevoked}. Unlike
     * {@link #resolve(String)} this tells when a name is no event type, so that a setting
     * for nothing is noticed.
     * @param name an event type as a configuration has it
     * @return the event type URI; {@code null} for a name that is neither an absolute URI
     * (RFC 8417, section 2.2 has event types as URIs) nor an alias
     */
    public static String resolveName(String name) {
        if (name == null) {
            return null;
        }
        String resolved = resolve(name);
        if (isAbsoluteUri(resolved)) {
            return resolved;
        }
        String found = null;
        for (Map.Entry<String, String> alias : URI_BY_ALIAS.entrySet()) {
            if (alias.getKey().equalsIgnoreCase(name)) {
                if (found != null && !found.equals(alias.getValue())) {
                    return null;
                }
                found = alias.getValue();
            }
        }
        return found;
    }

    private static boolean isAbsoluteUri(String eventType) {
        try {
            return new URI(eventType).isAbsolute();
        }
        catch (URISyntaxException ex) {
            return false;
        }
    }

    /**
     * Returns the alias of the given event type URI, or the URI itself if it has none.
     */
    public static String aliasOf(String eventTypeUri) {
        return ALIAS_BY_URI.getOrDefault(eventTypeUri, eventTypeUri);
    }

}
