package org.easyssf.transmitter.jdbc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * The keys of the tables: the SHA-256 of what a row is looked up by, in lower-case hex.
 * An issuer is a URL of any length and a subject a JSON object, neither of which is a
 * column to put a unique index on; and a key that is hex compares the same under every
 * collation, where the default ones of MySQL and MariaDB take {@code A} for {@code a}.
 */
final class SsfJdbcKeys {

    private SsfJdbcKeys() {
    }

    /**
     * @param parts what the key stands for; the same parts in the same order give the
     * same key, and no two lists of parts the same text
     */
    static String of(String... parts) {
        StringBuilder text = new StringBuilder();
        for (String part : parts) {
            // the length keeps ("ab", "c") apart from ("a", "bc")
            text.append(part.length()).append(':').append(part);
        }
        return sha256(text.toString());
    }

    /**
     * @param subject a subject identifier, simple or complex
     * @return a key that is the same for the same members in whatever order they come
     */
    static String ofSubject(Map<String, Object> subject) {
        return sha256(JSONObjectUtils.toJSONString(sorted(subject)));
    }

    private static Map<String, Object> sorted(Map<?, ?> map) {
        Map<String, Object> sorted = new TreeMap<>();
        map.forEach((name, value) -> sorted.put(String.valueOf(name), sortedValue(value)));
        return sorted;
    }

    private static Object sortedValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            return sorted(map);
        }
        if (value instanceof Collection<?> values) {
            return values.stream().map(SsfJdbcKeys::sortedValue).toList();
        }
        return value;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", ex);
        }
    }

}
