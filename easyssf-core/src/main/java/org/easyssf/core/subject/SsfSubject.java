package org.easyssf.core.subject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.easyssf.core.support.SsfCollections;
import org.easyssf.core.support.SsfTypeUtil;

/**
 * The subject of a SET (its {@code sub_id} claim): a simple subject identifier (RFC
 * 9493), or a complex subject whose members ({@code user}, {@code session},
 * {@code device}, {@code tenant}, ...) are identifiers.
 *
 * <p>
 * {@link #userIdentifier()} and {@link #session()} are the two members the receiver acts
 * on, and {@link #issuer()}, {@link #subject()}, {@link #sessionId()}, {@link #email()}
 * and {@link #opaqueId()} are shortcuts to their most common values. Everything else is
 * available through {@link #member(String)} and {@link #raw()}.
 *
 * <p>
 * Keycloak reports the revocation of all sessions of a user with a {@code session} member
 * whose identifier is {@value #ALL_SESSIONS}. Such a subject is resolved like one that
 * names only the user: it has no {@link #session()}.
 *
 * @param raw the subject identifier as received, empty if the SET carried none
 * @param identifier the identifier of a simple subject, {@code null} for a complex
 * subject or none
 * @param members the members of a complex subject by name, empty for a simple subject
 */
public record SsfSubject(
        Map<String, Object> raw,
        SsfSubjectIdentifier identifier,
        Map<String, SsfSubjectIdentifier> members
) {

    /**
     * Session identifier Keycloak uses to refer to all sessions of a user.
     */
    public static final String ALL_SESSIONS = "ALL";

    public static final String USER = "user";

    public static final String SESSION = "session";

    public static final String DEVICE = "device";

    public static final String APPLICATION = "application";

    public static final String TENANT = "tenant";

    public static final String ORG_UNIT = "org_unit";

    public static final String GROUP = "group";

    /**
     * The members of a complex subject this class gives access to, in the order of the
     * SSF specification: {@code user}, {@code session}, {@code device},
     * {@code application}, {@code tenant}, {@code org_unit}, {@code group}.
     */
    public static final Set<String> MEMBERS = Collections
        .unmodifiableSet(new LinkedHashSet<>(List.of(USER, SESSION, DEVICE, APPLICATION, TENANT, ORG_UNIT, GROUP)));

    private static final SsfSubject EMPTY = new SsfSubject(Map.of(), null, Map.of());

    public SsfSubject {
        raw = SsfCollections.copyOf((raw != null) ? raw : Map.of());
        members = SsfCollections.copyOf((members != null) ? members : Map.of());
    }

    public static SsfSubject empty() {
        return EMPTY;
    }

    // ---- for whoever names a subject rather than reads one: the subject of each
    // identifier of SsfSubjectIdentifiers

    /**
     * A subject identified by its issuer and its identifier at that issuer.
     * @see SsfSubjectIdentifiers#issSub(String, String)
     */
    public static SsfSubject issSub(String issuer, String subject) {
        return from(SsfSubjectIdentifiers.issSub(issuer, subject));
    }

    /**
     * @see SsfSubjectIdentifiers#email(String)
     */
    public static SsfSubject email(String email) {
        return from(SsfSubjectIdentifiers.email(email));
    }

    /**
     * @see SsfSubjectIdentifiers#opaque(String)
     */
    public static SsfSubject opaque(String id) {
        return from(SsfSubjectIdentifiers.opaque(id));
    }

    /**
     * A subject identified by an {@code acct:} URI (RFC 7565).
     * @see SsfSubjectIdentifiers#account(String)
     */
    public static SsfSubject account(String uri) {
        return from(SsfSubjectIdentifiers.account(uri));
    }

    /**
     * @see SsfSubjectIdentifiers#phoneNumber(String)
     */
    public static SsfSubject phoneNumber(String phoneNumber) {
        return from(SsfSubjectIdentifiers.phoneNumber(phoneNumber));
    }

    /**
     * @see SsfSubjectIdentifiers#did(String)
     */
    public static SsfSubject did(String url) {
        return from(SsfSubjectIdentifiers.did(url));
    }

    /**
     * @see SsfSubjectIdentifiers#uri(String)
     */
    public static SsfSubject uri(String uri) {
        return from(SsfSubjectIdentifiers.uri(uri));
    }

    /**
     * A SCIM resource (RFC 9967, section 2.1).
     * @see SsfSubjectIdentifiers#scim(String)
     */
    public static SsfSubject scim(String uri) {
        return from(SsfSubjectIdentifiers.scim(uri));
    }

    /**
     * @see SsfSubjectIdentifiers#scim(String, String)
     */
    public static SsfSubject scim(String uri, String externalId) {
        return from(SsfSubjectIdentifiers.scim(uri, externalId));
    }

    /**
     * A subject known by several identifiers.
     * @see SsfSubjectIdentifiers#aliases(List)
     */
    public static SsfSubject aliases(List<Map<String, Object>> identifiers) {
        return from(SsfSubjectIdentifiers.aliases(identifiers));
    }

    /**
     * A complex subject (SSF 1.0, section 3.2) of the members given by name, see
     * {@link #MEMBERS}.
     * @see SsfSubjectIdentifiers#complex(Map)
     */
    public static SsfSubject complex(Map<String, Map<String, Object>> members) {
        return from(SsfSubjectIdentifiers.complex(members));
    }

    /**
     * A complex subject of a user and a session of that user.
     * @see SsfSubjectIdentifiers#complex(Map, Map)
     */
    public static SsfSubject complex(Map<String, Object> user, Map<String, Object> session) {
        return from(SsfSubjectIdentifiers.complex(user, session));
    }

    /**
     * Resolves the given subject identifier.
     * @param subjectId the {@code sub_id} claim, may be {@code null}
     */
    public static SsfSubject from(Map<String, Object> subjectId) {
        if (subjectId == null || subjectId.isEmpty()) {
            return EMPTY;
        }
        String format = (subjectId.get("format") instanceof String value) ? value : null;
        // Early SSF drafts used complex subjects without a format member
        boolean complex = "complex".equals(format) || (format == null && hasMembers(subjectId));
        if (!complex) {
            return new SsfSubject(subjectId, SsfSubjectIdentifier.from(subjectId), Map.of());
        }
        Map<String, SsfSubjectIdentifier> members = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : subjectId.entrySet()) {
            if (entry.getValue() instanceof Map<?, ?> member) {
                SsfSubjectIdentifier identifier = SsfSubjectIdentifier.from(SsfTypeUtil.asMap(member));
                if (identifier != null) {
                    members.put(entry.getKey(), identifier);
                }
            }
        }
        SsfSubjectIdentifier session = members.get(SESSION);
        if (session != null && session.isOpaque() && ALL_SESSIONS.equals(session.value())
                && members.containsKey(USER)) {
            members.remove(SESSION);
        }
        return new SsfSubject(subjectId, null, members);
    }

    /**
     * @return the names of the members of a complex subject, whether or not
     * {@link #member(String)} can read them; empty for a simple subject
     */
    public Set<String> memberNames() {
        if (this.identifier != null) {
            return Set.of();
        }
        Set<String> names = new LinkedHashSet<>();
        for (Map.Entry<String, Object> entry : this.raw.entrySet()) {
            if (!"format".equals(entry.getKey()) && entry.getValue() instanceof Map<?, ?>) {
                names.add(entry.getKey());
            }
        }
        return Collections.unmodifiableSet(names);
    }

    private static boolean hasMembers(Map<String, Object> subjectId) {
        return subjectId.values().stream().anyMatch(Map.class::isInstance);
    }

    /**
     * Whether this is a complex subject.
     */
    public boolean isComplex() {
        return !this.members.isEmpty();
    }

    /**
     * @return the member of a complex subject with the given name, {@code null} if absent
     */
    public SsfSubjectIdentifier member(String name) {
        return this.members.get(name);
    }

    public SsfSubjectIdentifier user() {
        return member(USER);
    }

    public SsfSubjectIdentifier session() {
        return member(SESSION);
    }

    public SsfSubjectIdentifier device() {
        return member(DEVICE);
    }

    public SsfSubjectIdentifier application() {
        return member(APPLICATION);
    }

    public SsfSubjectIdentifier tenant() {
        return member(TENANT);
    }

    public SsfSubjectIdentifier orgUnit() {
        return member(ORG_UNIT);
    }

    public SsfSubjectIdentifier group() {
        return member(GROUP);
    }

    /**
     * The identifier that names the user: the {@code user} member of a complex subject,
     * or the identifier of a simple subject unless it is {@code opaque}, which may as
     * well name a session (see {@link #opaqueId()}).
     * @return the identifier, {@code null} if the subject does not name a user
     */
    public SsfSubjectIdentifier userIdentifier() {
        if (this.identifier != null) {
            return this.identifier.isOpaque() ? null : this.identifier;
        }
        return user();
    }

    /**
     * @return the issuer of the user, from an {@code iss_sub} identifier, may be
     * {@code null}
     */
    public String issuer() {
        SsfSubjectIdentifier user = userIdentifier();
        return (user != null) ? user.issuer() : null;
    }

    /**
     * @return the identifier of the user at the issuer: {@code sub} of an {@code iss_sub}
     * identifier, or the {@code id} of an {@code opaque} user of a complex subject, may
     * be {@code null}
     */
    public String subject() {
        SsfSubjectIdentifier user = userIdentifier();
        return (user != null && (user.isIssSub() || user.isOpaque())) ? user.value() : null;
    }

    /**
     * @return the identifier of the session, may be {@code null}
     */
    public String sessionId() {
        SsfSubjectIdentifier session = session();
        return (session != null) ? session.value() : null;
    }

    /**
     * @return the email address of the user, from an {@code email} identifier, may be
     * {@code null}
     */
    public String email() {
        SsfSubjectIdentifier user = userIdentifier();
        return (user != null && user.isEmail()) ? user.value() : null;
    }

    /**
     * @return the identifier of a simple {@code opaque} subject, which does not tell
     * whether it names a user or a session, may be {@code null}
     */
    public String opaqueId() {
        return (this.identifier != null && this.identifier.isOpaque()) ? this.identifier.value() : null;
    }

    /**
     * Whether the SET carried no subject identifier that could be resolved.
     */
    public boolean isEmpty() {
        return this.identifier == null && this.members.isEmpty();
    }

    /**
     * Whether this subject identifies a user (as opposed to only a session).
     */
    public boolean hasUser() {
        return userIdentifier() != null;
    }

    /**
     * Returns this subject without its session, i.e. widened to the user.
     */
    public SsfSubject withoutSession() {
        if (session() == null) {
            return this;
        }
        Map<String, SsfSubjectIdentifier> members = new LinkedHashMap<>(this.members);
        members.remove(SESSION);
        return new SsfSubject(this.raw, this.identifier, members);
    }

}
