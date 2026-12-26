package org.easyssf.core.jdbc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.easyssf.core.support.SsfAssert;

/**
 * The keys of tables: the SHA-256 of what a row is looked up by, in lower-case hex. An
 * issuer is a URL of any length, which is no column to put a unique index on; and a key
 * that is hex compares the same under every collation, where the default ones of MySQL
 * and MariaDB take {@code A} for {@code a}.
 */
public final class SsfJdbcKeys {

    private SsfJdbcKeys() {
    }

    /**
     * @param parts what the key stands for; the same parts in the same order give the
     * same key, and no two lists of parts the same key
     * @return the key, 64 characters
     */
    public static String of(String... parts) {
        SsfAssert.notNull(parts, "parts must not be null");
        StringBuilder text = new StringBuilder();
        for (String part : parts) {
            // the length keeps ("ab", "c") apart from ("a", "bc")
            text.append(part.length()).append(':').append(part);
        }
        return ofText(text.toString());
    }

    /**
     * @param text what the key stands for as it is, a document in a canonical form for
     * instance
     * @return the key, 64 characters: the SHA-256 of the text in UTF-8
     */
    public static String ofText(String text) {
        SsfAssert.notNull(text, "text must not be null");
        try {
            return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", ex);
        }
    }

}
