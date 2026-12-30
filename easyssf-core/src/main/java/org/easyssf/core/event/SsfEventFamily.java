package org.easyssf.core.event;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

import org.easyssf.core.support.SsfAssert;

/**
 * A family of event types: the event types of one specification, or of an application,
 * known by the namespace their URIs begin with. A later event type of a specification is
 * of its family before easyssf has a constant for it.
 *
 * <p>
 * The families of the specifications that are final are constants: {@link #SSF},
 * {@link #CAEP}, {@link #RISC} and {@link #SCIM}. Any other is
 * {@link #register(String, String) registered} under a name: the event types of an
 * application, or of a profile that is still a draft and whose namespace may change, the
 * Workload Identity Shared Events profile (OpenID WISE) for instance:
 *
 * <pre>{@code
 * SsfEventFamily wise = SsfEventFamily.register("wise", "https://schemas.openid.net/secevent/wise/event-type/");
 * }</pre>
 *
 * A registered family is found like the others, by {@link #of(String)} and
 * {@link #named(String)}, and a configuration names it where it names a family. It is
 * registered for the whole application, as an alias of {@link SsfEventTypes} is, and
 * before it is used.
 */
public final class SsfEventFamily {

    /**
     * By name whatever its case is, compared as {@link String#equalsIgnoreCase} compares
     * and as {@link SsfEventTypes} finds an alias in another case: the two have to agree
     * on which names are the same, or a name could be a family for the one and an alias
     * for the other. Lower case of the whole name is another comparison: it takes the
     * dotted capital I (U+0130) for another letter than i, which the first does not.
     */
    private static final Map<String, SsfEventFamily> BY_NAME = new ConcurrentSkipListMap<>(
            String.CASE_INSENSITIVE_ORDER);

    private static final List<SsfEventFamily> ALL = new CopyOnWriteArrayList<>();

    /**
     * A family or an alias is registered by one thread at a time: {@link SsfEventTypes}
     * registers its aliases under this lock as well, so that a name cannot become a
     * family and an alias at once.
     */
    static final ReentrantLock registration = new ReentrantLock();

    /**
     * The events about a stream itself (SSF 1.0, section 8.1.4 and 8.1.5): verification
     * and stream updated. A receiver does not ask for them and a transmitter does not
     * list them as supported.
     */
    public static final SsfEventFamily SSF = builtIn("SSF", "https://schemas.openid.net/secevent/ssf/event-type/");

    /**
     * The events of the Continuous Access Evaluation Profile (CAEP 1.0).
     */
    public static final SsfEventFamily CAEP = builtIn("CAEP", "https://schemas.openid.net/secevent/caep/event-type/");

    /**
     * The events of the Risk Incident Sharing and Coordination Profile (RISC 1.0).
     */
    public static final SsfEventFamily RISC = builtIn("RISC", "https://schemas.openid.net/secevent/risc/event-type/");

    /**
     * SCIM Events (RFC 9967).
     */
    public static final SsfEventFamily SCIM = builtIn("SCIM", "urn:ietf:params:scim:event:");

    private final String name;

    private final String namespace;

    private final boolean builtIn;

    private SsfEventFamily(String name, String namespace, boolean builtIn) {
        this.name = name;
        this.namespace = namespace;
        this.builtIn = builtIn;
    }

    private static SsfEventFamily builtIn(String name, String namespace) {
        SsfEventFamily family = new SsfEventFamily(name, namespace, true);
        BY_NAME.put(name, family);
        ALL.add(family);
        return family;
    }

    /**
     * Registers a family of event types under a name, or returns the one that is
     * registered under that name with that namespace already.
     * @param name the name a configuration refers to the family by, {@code wise} for
     * instance; found whatever its case is, see {@link #named(String)}. A name without
     * {@code :} or {@code /}, so that it cannot be mistaken for a URI, and none that is
     * an alias of an event type in any case: where a configuration names a family or an
     * event type, in the age a SET may have for instance, the name has to tell which
     * @param namespace what the event type URIs of the family begin with: an absolute URI
     * that ends with {@code /} or {@code :}, so that it is the start of whole event types
     * and of no others
     * @return the family
     * @throws IllegalArgumentException if the name is the one of another family or an
     * alias of an event type, or the namespace the one of another family, one of a
     * specification among them
     */
    public static SsfEventFamily register(String name, String namespace) {
        SsfAssert.hasText(name, "name must not be empty");
        SsfAssert.hasText(namespace, "namespace must not be empty");
        SsfAssert.isTrue(name.equals(name.strip()) && name.chars().noneMatch(Character::isWhitespace),
                "name must not hold whitespace: " + name);
        SsfAssert.isTrue(!name.contains(":") && !name.contains("/"),
                "name must be a name without ':' or '/' and no URI: " + name);
        SsfAssert.isTrue(isAbsoluteUri(namespace) && (namespace.endsWith("/") || namespace.endsWith(":")),
                "namespace must be an absolute URI that ends with / or : and was " + namespace);
        registration.lock();
        try {
            SsfEventFamily named = BY_NAME.get(name);
            if (named != null) {
                SsfAssert.isTrue(named.namespace.equals(namespace), "The event family " + named.name
                        + " has the namespace " + named.namespace + " and cannot have " + namespace + " as well");
                return named;
            }
            SsfAssert.isTrue(!SsfEventTypes.isAliasInAnyCase(name), "The name " + name
                    + " is an alias of an event type and cannot be the name of an event family as well");
            for (SsfEventFamily family : ALL) {
                SsfAssert.isTrue(!family.namespace.equals(namespace), "The namespace " + namespace
                        + " is the one of the event family " + family.name + " and cannot be the one of " + name);
            }
            SsfEventFamily family = new SsfEventFamily(name, namespace, false);
            BY_NAME.put(name, family);
            ALL.add(family);
            return family;
        }
        finally {
            registration.unlock();
        }
    }

    /**
     * Names event types of this family, each by what follows the namespace in its URI:
     * {@code workload-disabled} for
     * {@code https://schemas.openid.net/secevent/wise/event-type/workload-disabled}. Each
     * gets the alias the event types of the specifications have, the name of the family
     * and the name of the event type in Pascal case, {@link #aliasOf(String)
     * WiseWorkloadDisabled}, by which it is named wherever an event type is, and all of
     * them together by the name of the family, see
     * {@link SsfEventTypes#resolveAll(Collection)}.
     * @param eventNames the names of the event types, as they end their URIs
     * @return this family
     * @throws IllegalArgumentException if an alias is taken by another event type, or is
     * the name of a family
     */
    public SsfEventFamily registerEventTypes(Collection<String> eventNames) {
        SsfAssert.notNull(eventNames, "eventNames must not be null");
        for (String eventName : eventNames) {
            SsfEventTypes.registerAlias(aliasOf(eventName), eventType(eventName));
        }
        return this;
    }

    /**
     * @param eventNames the names of the event types, as they end their URIs
     * @return this family
     * @see #registerEventTypes(Collection)
     */
    public SsfEventFamily registerEventTypes(String... eventNames) {
        return registerEventTypes(List.of(eventNames));
    }

    /**
     * The URI of an event type of this family by its name, which is what follows the
     * namespace: {@code credential-issued} is
     * {@code https://schemas.openid.net/secevent/wise/event-type/credential-issued}. The
     * name may begin with the separator the namespace ends with,
     * {@code /credential-issued}, and may be the whole URI, if it is one of this family.
     * @param eventName the name of an event type of this family, or its URI
     * @return the URI of the event type: the namespace and the name
     * @throws IllegalArgumentException for a URI of another namespace, and for a name
     * that is empty or holds whitespace
     */
    public String eventType(String eventName) {
        return this.namespace + eventName(eventName);
    }

    /**
     * The name of an event type as it follows the namespace, from what a configuration
     * may write for it.
     */
    private String eventName(String eventName) {
        SsfAssert.hasText(eventName, "eventName must not be empty");
        String name = eventName.strip();
        if (name.startsWith(this.namespace)) {
            name = name.substring(this.namespace.length());
        }
        else {
            // a URL or a URN of another namespace; a name may hold a colon itself, as
            // prov:create:full of SCIM does
            SsfAssert.isTrue(!name.contains("://") && !name.regionMatches(true, 0, "urn:", 0, 4),
                    "The event type " + name + " is not one of the family " + this.name
                            + ", whose event types begin with " + this.namespace);
            // "/credential-issued" below a namespace that ends with "/"
            String separator = this.namespace.substring(this.namespace.length() - 1);
            if (name.startsWith(separator)) {
                name = name.substring(1);
            }
        }
        SsfAssert.isTrue(!name.isEmpty() && name.chars().noneMatch(Character::isWhitespace),
                "The name of an event type must not be empty and not hold whitespace: '" + eventName + "'");
        SsfAssert.isTrue(isAbsoluteUri(this.namespace + name),
                "The event type of the family " + this.name + " must be an absolute URI: " + this.namespace + name);
        return name;
    }

    /**
     * The alias of an event type of this family, as the event types of the specifications
     * have theirs: the name of the family and the name of the event type, each word with
     * a capital, without what is between the words. An existing alias of a built-in
     * family takes precedence. {@code session-revoked} of {@code CAEP} is
     * {@code CaepSessionRevoked}, {@code prov:create:full} of {@code SCIM} is
     * {@code ScimProvCreateFull}.
     * @param eventName the name of the event type, as it ends its URI, or what
     * {@link #eventType(String)} takes for it
     */
    public String aliasOf(String eventName) {
        String name = eventName(eventName);
        if (this.builtIn) {
            // Some aliases spell out more than the URI, as in ScimMiscAsyncResponse.
            String uri = this.namespace + name;
            String alias = SsfEventTypes.aliasOf(uri);
            if (!alias.equals(uri)) {
                return alias;
            }
        }
        return pascalCase(this.name) + pascalCase(name);
    }

    private static String pascalCase(String name) {
        StringBuilder pascal = new StringBuilder();
        for (String word : name.split("[^\\p{Alnum}]+")) {
            if (word.isEmpty()) {
                continue;
            }
            // a word in capitals is a word: CAEP is Caep
            String rest = word.substring(1);
            pascal.append(word.substring(0, 1).toUpperCase(Locale.ROOT))
                .append(word.equals(word.toUpperCase(Locale.ROOT)) ? rest.toLowerCase(Locale.ROOT) : rest);
        }
        return pascal.toString();
    }

    /**
     * @return the families: those of the specifications, then the registered ones in the
     * order they were registered in
     */
    public static List<SsfEventFamily> values() {
        return List.copyOf(ALL);
    }

    /**
     * @param name the name of a family, in any case: {@code caep} is {@link #CAEP}
     * @return the family of that name, {@code null} if there is none, which includes
     * {@code null}
     */
    public static SsfEventFamily named(String name) {
        return (name != null) ? BY_NAME.get(name) : null;
    }

    /**
     * @param eventTypeUri an event type URI
     * @return the family whose namespace the URI is in, {@code null} if it is in none,
     * which includes {@code null}; of two families of which one namespace is the start of
     * the other, the one with the longer namespace
     */
    public static SsfEventFamily of(String eventTypeUri) {
        SsfEventFamily found = null;
        if (eventTypeUri != null) {
            for (SsfEventFamily family : ALL) {
                if (eventTypeUri.startsWith(family.namespace)
                        && (found == null || family.namespace.length() > found.namespace.length())) {
                    found = family;
                }
            }
        }
        return found;
    }

    /**
     * @return the name of the family: {@code SSF}, {@code CAEP}, {@code RISC} and
     * {@code SCIM} for the ones of the specifications, and the name a registered one was
     * registered under
     */
    public String name() {
        return this.name;
    }

    /**
     * What the event type URIs of the family begin with.
     */
    public String namespace() {
        return this.namespace;
    }

    /**
     * @return whether the family is one of a specification that is final, a constant of
     * this class, and not a registered one
     */
    public boolean isBuiltIn() {
        return this.builtIn;
    }

    /**
     * @return the names of the families as a configuration writes them, for a message
     * that says which there are: in lower case where that is a name the family is
     * {@link #named(String) found} by, and as it was registered otherwise, as lower case
     * is not the same name for every letter
     */
    public static List<String> names() {
        List<String> names = new ArrayList<>();
        for (SsfEventFamily family : ALL) {
            String lowerCase = family.name.toLowerCase(Locale.ROOT);
            names.add((named(lowerCase) == family) ? lowerCase : family.name);
        }
        return names;
    }

    @Override
    public String toString() {
        return this.name;
    }

    private static boolean isAbsoluteUri(String namespace) {
        try {
            return new URI(namespace).isAbsolute();
        }
        catch (URISyntaxException ex) {
            return false;
        }
    }

}
