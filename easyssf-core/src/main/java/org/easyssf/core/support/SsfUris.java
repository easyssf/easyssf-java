package org.easyssf.core.support;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What both sides of SSF ask of a URL. Not part of the public API.
 */
public final class SsfUris {

    private SsfUris() {
    }

    /**
     * A URL as a message or a log may have it: scheme, host, port and path, and whether
     * something was left out. A query may hold a secret, a transmitter that puts a token
     * into the URL of its poll endpoint for instance, and so may the user information; a
     * message ends up in logs, in the health of an application and in what an error
     * handler shows.
     * @param uri the URL, may be {@code null}
     * @return the URL without user information, query and fragment
     */
    public static String forMessage(URI uri) {
        if (uri == null) {
            return "null";
        }
        if (uri.getHost() == null) {
            // not a URL with a host: only what says of what kind it is
            return (uri.getScheme() != null) ? uri.getScheme() + ":(left out)" : "(left out)";
        }
        StringBuilder shown = new StringBuilder();
        if (uri.getScheme() != null) {
            shown.append(uri.getScheme()).append("://");
        }
        shown.append(uri.getHost());
        if (uri.getPort() != -1) {
            shown.append(':').append(uri.getPort());
        }
        if (uri.getRawPath() != null) {
            shown.append(uri.getRawPath());
        }
        boolean cut = uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null;
        return cut ? shown + " (the rest of the URL is left out)" : shown.toString();
    }

    /**
     * {@link #forMessage(URI)} for text that is a URL, is meant to be one, or is
     * something else: a value of a configuration that is refused for not being a URL, or
     * the name of a transmitter under which the same thing is kept as under a URL.
     * @param text the text, may be {@code null}
     * @return a URL without what may be a secret; text that has nothing of a URL as it is
     */
    public static String forMessage(String text) {
        if (text == null) {
            return "null";
        }
        try {
            URI uri = URI.create(text);
            if (uri.getHost() != null) {
                return forMessage(uri);
            }
        }
        catch (IllegalArgumentException ex) {
            // not a URL: what is before its query is shown below
        }
        int cut = firstOf(text, '?', '#');
        String shown = (cut >= 0) ? text.substring(0, cut) : text;
        if (shown.indexOf('@') >= 0) {
            // user information, wherever a URL that cannot be parsed has it
            return "(left out)";
        }
        return (cut >= 0) ? shown + " (the rest of the URL is left out)" : shown;
    }

    private static int firstOf(String text, char first, char second) {
        int a = text.indexOf(first);
        int b = text.indexOf(second);
        return (a < 0) ? b : (b < 0) ? a : Math.min(a, b);
    }

    /**
     * A message of something else, an exception of an HTTP client for instance, without
     * the URL it may quote: every occurrence of the URL is replaced by
     * {@link #forMessage(URI)}, and so are its query, its fragment and its user
     * information where they stand alone.
     * @param message the message, may be {@code null}
     * @param uri the URL that was called
     * @return the message without what the URL may hold of a secret
     */
    public static String withoutSecretsOf(String message, URI uri) {
        if (message == null || uri == null) {
            return message;
        }
        String scrubbed = message.replace(uri.toString(), forMessage(uri))
            .replace(uri.toASCIIString(), forMessage(uri));
        for (String part : new String[] { uri.getRawQuery(), uri.getQuery(), uri.getRawFragment(), uri.getRawUserInfo(),
                uri.getUserInfo() }) {
            if (part != null && !part.isEmpty()) {
                scrubbed = scrubbed.replace(part, "(left out)");
            }
        }
        return scrubbed;
    }

    /**
     * Something that looks like a URL in a text: up to the next blank, quote or angle
     * bracket. Brackets, commas and semicolons are part of it, as a URL may have them: an
     * IPv6 address, path parameters, a list in a query.
     */
    private static final Pattern URL_IN_TEXT = Pattern.compile("[A-Za-z][A-Za-z0-9+.-]*://[^\\s\"'<>]+");

    /** what ends a sentence or a clause and is no part of a URL that stands before it */
    private static final String AFTER_A_URL = ".,;:!?)]}";

    /**
     * A text of somebody else, the message of an exception or what a transmitter says
     * about an error, without what the URLs in it may hold of a secret: every URL it
     * quotes is replaced by {@link #forMessage(String)}. For a text that is stored, shown
     * by a health check or logged, where it is not known which URL it quotes.
     * @param text the text, may be {@code null}
     * @return the text with its URLs cut to scheme, host, port and path
     */
    public static String withoutUrlSecrets(String text) {
        if (text == null || !text.contains("://")) {
            return text;
        }
        return URL_IN_TEXT.matcher(text).replaceAll((found) -> {
            String url = found.group();
            int end = url.length();
            // a URL with a query or user information is shown without them, and with them
            // goes whatever follows; one without keeps the punctuation of its sentence
            while (end > 0 && AFTER_A_URL.indexOf(url.charAt(end - 1)) >= 0) {
                end--;
            }
            String shown = forMessage(url.substring(0, end));
            boolean cut = !shown.equals(url.substring(0, end));
            return Matcher.quoteReplacement(cut ? forMessage(url) : shown + url.substring(end));
        });
    }

    /**
     * An exception and its causes in a line, each by its type and its message without the
     * secrets of URLs: for a log that would otherwise print the exception with its causes
     * as they are. An HTTP client may name the URL it called in the message of a cause,
     * Spring's {@code RestClient} does.
     * @param ex the exception, may be {@code null}
     * @return the types and messages of the chain, the outermost first
     */
    public static String describe(Throwable ex) {
        StringBuilder chain = new StringBuilder();
        int depth = 0;
        for (Throwable cause = ex; cause != null && depth < 8; cause = cause.getCause(), depth++) {
            if (depth > 0) {
                chain.append("; caused by ");
            }
            chain.append(cause.getClass().getName());
            if (cause.getMessage() != null) {
                chain.append(": ").append(withoutUrlSecrets(cause.getMessage()));
            }
        }
        return chain.toString();
    }

    /**
     * @return whether the host of the URI is a loopback address: {@code localhost} and
     * names under it (RFC 6761, section 6.3), an IPv4 address in {@code 127.0.0.0/8} (RFC
     * 1122, section 3.2.1.3) or the IPv6 loopback address {@code ::1}, also as the
     * IPv4-mapped {@code ::ffff:127.0.0.1}. A host name that merely starts with
     * {@code 127.} is not: it resolves wherever its owner points it.
     */
    public static boolean isLoopback(URI uri) {
        String host = uri.getHost();
        if (host == null) {
            return false;
        }
        host = host.toLowerCase(Locale.ROOT);
        return host.equals("localhost") || host.endsWith(".localhost") || isIpv4Loopback(host) || isIpv6Loopback(host);
    }

    /**
     * A bracketed IPv6 literal (RFC 3986, section 3.2.2), parsed without a lookup: only a
     * literal is handed to {@link InetAddress}, a name would be resolved through DNS.
     */
    private static boolean isIpv6Loopback(String host) {
        if (!host.startsWith("[") || !host.endsWith("]")) {
            return false;
        }
        try {
            return InetAddress.getByName(host).isLoopbackAddress();
        }
        catch (UnknownHostException ex) {
            return false;
        }
    }

    /**
     * A dotted-quad IPv4 address with 127 as the first octet, nothing else: neither a
     * name such as {@code 127.attacker.example} nor a shorthand such as {@code 127.1}.
     */
    private static boolean isIpv4Loopback(String host) {
        if (!host.startsWith("127.")) {
            return false;
        }
        String[] octets = host.split("\\.", -1);
        if (octets.length != 4) {
            return false;
        }
        for (String octet : octets) {
            if (octet.isEmpty() || octet.length() > 3 || !octet.chars().allMatch(Character::isDigit)
                    || Integer.parseInt(octet) > 255) {
                return false;
            }
        }
        return true;
    }

}
