package org.easyssf.core.support;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

import org.easyssf.core.http.SsfHttpException;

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
     * What an exception has to say in a message that is stored or shown, the last error
     * of a poll in the health of an application for instance. An exception of easyssf
     * says it with its message, which is written here and names a URL without what may be
     * a secret. Any other one is named by its type and no more: the message of an HTTP
     * client, a parser or a handler of the application is text of somebody else, which
     * may quote a URL as it is, and what such a text holds cannot be told for certain.
     *
     * <p>
     * An exception is one of easyssf if its type is and easyssf made it: where it was
     * made is the first frame of its stack trace. An application can make an exception of
     * easyssf as well, a store or a token provider of its own for instance, and what it
     * says there are its words; so is what an exception without a stack trace says. The
     * one type an integration is meant to say something with is {@link SsfHttpException},
     * whose message is shown wherever it was made.
     * @param ex the exception, may be {@code null}
     * @return its message if it is one of easyssf, otherwise the name of its type
     */
    public static String reasonOf(Throwable ex) {
        if (ex == null) {
            return "unknown";
        }
        String type = ex.getClass().getName();
        // not the exceptions of the JDBC stores, which quote what the database said: a
        // refused duplicate names the key, the poll endpoint of a transmitter for
        // instance
        boolean ownWords = type.startsWith("org.easyssf.") && !type.startsWith("org.easyssf.core.jdbc.")
                && (ex instanceof SsfHttpException || madeByEasyssf(ex));
        return (ownWords && ex.getMessage() != null) ? ex.getMessage() : type;
    }

    private static boolean madeByEasyssf(Throwable ex) {
        StackTraceElement[] frames = ex.getStackTrace();
        return frames.length > 0 && frames[0].getClassName().startsWith("org.easyssf.");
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
