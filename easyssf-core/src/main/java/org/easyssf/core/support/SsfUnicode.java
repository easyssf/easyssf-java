package org.easyssf.core.support;

/**
 * Text that is not Unicode. A JSON document may hold an escaped surrogate without its
 * pair, {@code "\uD800"} (RFC 8259, section 8.2), which a Java {@code String} keeps as it
 * is. Such text does not survive where it leaves the JVM: encoded as UTF-8, in a request
 * or by a database driver, the surrogate is replaced or refused, so that an identifier is
 * no longer the one that was received.
 */
public final class SsfUnicode {

    private SsfUnicode() {
    }

    /**
     * @return whether the text is Unicode: every surrogate has its pair. {@code true} for
     * {@code null}
     */
    public static boolean isWellFormed(CharSequence text) {
        return text == null || indexOfUnpairedSurrogate(text, 0) < 0;
    }

    /**
     * Writes the surrogates without a pair as the escapes they came as, {@code \uD800}.
     * For a JSON document from a writer that leaves them as they are: they can only be
     * part of a string there, where the escape stands for them (RFC 8259, section 7).
     * @param json a JSON document
     * @return the document with every unpaired surrogate escaped, the same instance if
     * there is none
     */
    public static String escapeUnpairedSurrogates(String json) {
        if (json == null) {
            return null;
        }
        int unpaired = indexOfUnpairedSurrogate(json, 0);
        if (unpaired < 0) {
            return json;
        }
        StringBuilder escaped = new StringBuilder(json.length() + 16);
        int from = 0;
        while (unpaired >= 0) {
            escaped.append(json, from, unpaired).append(String.format("\\u%04X", (int) json.charAt(unpaired)));
            from = unpaired + 1;
            unpaired = indexOfUnpairedSurrogate(json, from);
        }
        return escaped.append(json, from, json.length()).toString();
    }

    /**
     * Makes text for a person, a log message or the description of an error, fit for a
     * database: U+0000, which is Unicode but which PostgreSQL takes in no text column,
     * and every surrogate without its pair become U+FFFD, the replacement character. Not
     * for an identifier, which would be another one afterwards.
     * @param text the text, may be {@code null}
     * @return the text with these characters replaced, the same instance if there is none
     */
    public static String storable(String text) {
        if (text == null || (text.indexOf('\0') < 0 && indexOfUnpairedSurrogate(text, 0) < 0)) {
            return text;
        }
        StringBuilder storable = new StringBuilder(text);
        int unpaired = indexOfUnpairedSurrogate(text, 0);
        while (unpaired >= 0) {
            storable.setCharAt(unpaired, '\uFFFD');
            unpaired = indexOfUnpairedSurrogate(text, unpaired + 1);
        }
        for (int i = 0; i < storable.length(); i++) {
            if (storable.charAt(i) == '\0') {
                storable.setCharAt(i, '\uFFFD');
            }
        }
        return storable.toString();
    }

    private static int indexOfUnpairedSurrogate(CharSequence text, int from) {
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                i++;
            }
            else if (Character.isSurrogate(c)) {
                return i;
            }
        }
        return -1;
    }

}
