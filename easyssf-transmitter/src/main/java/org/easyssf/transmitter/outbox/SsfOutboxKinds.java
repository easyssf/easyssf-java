package org.easyssf.transmitter.outbox;

import java.util.Locale;

import org.easyssf.core.support.SsfAssert;

/**
 * The kinds of entries the transmitter writes into the outbox. A kind names who delivers
 * an entry; an application that keeps entries of its own in the same outbox gives them a
 * kind of its own. A kind is kept in lower case, see {@link #of(String)}.
 */
public final class SsfOutboxKinds {

    /**
     * A SET that is pushed to its receiver (RFC 8935).
     */
    public static final String PUSH = "ssf-push";

    /**
     * A SET its receiver fetches (RFC 8936).
     */
    public static final String POLL = "ssf-poll";

    private SsfOutboxKinds() {
    }

    /**
     * A kind as the outbox keeps it: in lower case. Whether {@code APP-MAIL} and
     * {@code app-mail} are one kind or two is otherwise up to where the outbox is kept:
     * one to a database that compares text without regard to case, as MySQL, MariaDB and
     * SQL Server do unless told otherwise, and two to one that does not, and in memory.
     * They are one everywhere. Everything that takes a kind goes through here, so that a
     * kind may be written either way.
     * @param kind the kind as somebody wrote it
     * @return the kind in lower case
     * @throws IllegalArgumentException for a kind that is empty
     */
    public static String of(String kind) {
        SsfAssert.hasText(kind, "kind must not be empty");
        return kind.toLowerCase(Locale.ROOT);
    }

}
