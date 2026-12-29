package org.easyssf.core.jdbc;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUnicode;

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
     * @return the key, 64 characters: the SHA-256 of the text in UTF-8. A surrogate
     * without its pair, which is no Unicode and which UTF-8 has no bytes for, is written
     * as the three bytes its number would have, so that two texts that differ in such a
     * character have two keys; {@code String.getBytes} writes {@code ?} for each of them
     */
    public static String ofText(String text) {
        SsfAssert.notNull(text, "text must not be null");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(text)));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", ex);
        }
    }

    private static byte[] bytes(String text) {
        if (SsfUnicode.isWellFormed(text)) {
            return text.getBytes(StandardCharsets.UTF_8);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(text.length() * 3);
        text.codePoints().forEach((codePoint) -> {
            if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) {
                // as UTF-8 would write a number of that size, which it never does for
                // these: no text that is Unicode has the same bytes
                bytes.write(0xE0 | (codePoint >> 12));
                bytes.write(0x80 | ((codePoint >> 6) & 0x3F));
                bytes.write(0x80 | (codePoint & 0x3F));
            }
            else {
                bytes.writeBytes(Character.toString(codePoint).getBytes(StandardCharsets.UTF_8));
            }
        });
        return bytes.toByteArray();
    }

}
