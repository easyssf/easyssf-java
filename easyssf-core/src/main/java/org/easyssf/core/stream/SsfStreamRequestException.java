package org.easyssf.core.stream;

import java.io.Serial;

/**
 * What a receiver supplied for a stream cannot be read: a member is missing or of the
 * wrong type. A transmitter answers with {@code 400 Bad Request} (SSF 1.0, section
 * 8.1.1.1).
 */
public class SsfStreamRequestException extends IllegalArgumentException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String member;

    /**
     * @param member the member that is wrong, e.g. {@code delivery.endpoint_url}
     * @param message what is wrong with it
     */
    public SsfStreamRequestException(String member, String message) {
        super(member + " " + message);
        this.member = member;
    }

    /**
     * The member that is wrong.
     */
    public String getMember() {
        return this.member;
    }

}
