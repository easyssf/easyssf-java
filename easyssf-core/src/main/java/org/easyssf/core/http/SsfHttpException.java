package org.easyssf.core.http;

import java.io.IOException;

/**
 * A failed HTTP call as easyssf describes it: its message is written here and names a URL
 * without its query, fragment and user information, which may hold a secret. That tells
 * it from the exception of an HTTP client, whose message may quote the URL it called as
 * it is, and which is therefore named by its type only where a message is stored or
 * shown, see {@link org.easyssf.core.support.SsfUris#reasonOf(Throwable)}.
 */
public class SsfHttpException extends IOException {

    private static final long serialVersionUID = 1L;

    /**
     * @param message what went wrong, without anything of a URL that may be a secret
     */
    public SsfHttpException(String message) {
        super(message);
    }

    /**
     * @param message what went wrong, without anything of a URL that may be a secret
     * @param cause what was underneath; its message is not shown with this one
     */
    public SsfHttpException(String message, Throwable cause) {
        super(message, cause);
    }

}
