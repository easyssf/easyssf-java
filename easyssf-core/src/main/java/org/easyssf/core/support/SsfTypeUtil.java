package org.easyssf.core.support;

import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Reads members of a JSON object that was parsed into maps, lists and scalars, as the
 * claims of a SET and of metadata are: lenient, so that a member of another type than
 * expected reads as absent and does not fail.
 */
public final class SsfTypeUtil {

    private SsfTypeUtil() {
    }

    /**
     * @param members the members of a JSON object
     * @param name the name of a member
     * @return the member if it is a string with text; {@code null} if it is absent, of
     * another type, empty or blank
     */
    public static String string(Map<String, ?> members, String name) {
        return (members != null && members.get(name) instanceof String value && !value.isBlank()) ? value : null;
    }

    /**
     * @param members the members of a JSON object
     * @param name the name of a member
     * @return the member as a URI if it is a string with text; {@code null} if it is
     * absent, of another type, empty or blank
     * @throws IllegalArgumentException if the string is not a URI (RFC 2396)
     */
    public static URI uri(Map<String, ?> members, String name) {
        String value = string(members, name);
        return (value != null) ? URI.create(value) : null;
    }

    /**
     * @param members the members of a JSON object
     * @param name the name of a member
     * @return the strings of the member if it is an array, without its elements of
     * another type; empty if it is absent or no array
     */
    public static List<String> strings(Map<String, ?> members, String name) {
        return strings((members != null) ? members.get(name) : null);
    }

    /**
     * @param value a JSON value
     * @return its strings if it is an array, without the elements of another type; empty
     * if it is {@code null} or no array
     */
    public static List<String> strings(Object value) {
        if (value instanceof Collection<?> values) {
            return values.stream().filter(String.class::isInstance).map(String.class::cast).toList();
        }
        return List.of();
    }

    /**
     * A JSON object as a map with names for keys, which is what a parser made it; for a
     * value that was checked to be a {@link Map} already.
     * @param value a JSON object
     * @return the same object
     * @throws ClassCastException if it is no map
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }

}
