package org.easyssf.transmitter.jdbc;

import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

import org.easyssf.core.jdbc.SsfJdbcKeys;

import com.nimbusds.jose.util.JSONObjectUtils;

/**
 * The key of a subject in the tables: a subject is a JSON object, which is no column to
 * put a unique index on, see {@link SsfJdbcKeys}.
 */
final class SsfJdbcSubjectKeys {

    private SsfJdbcSubjectKeys() {
    }

    /**
     * @param subject a subject identifier, simple or complex
     * @return a key that is the same for the same members in whatever order they come
     */
    static String of(Map<String, Object> subject) {
        return SsfJdbcKeys.ofText(JSONObjectUtils.toJSONString(sorted(subject)));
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
            return values.stream().map(SsfJdbcSubjectKeys::sortedValue).toList();
        }
        return value;
    }

}
