package org.easyssf.transmitter.auth;

/**
 * What whoever operates a transmitter does with it, as opposed to what a receiver does
 * with its own stream: an operation is an action on a kind of thing, and is asked of an
 * {@link SsfTransmitterAuthorizer} before it is done.
 */
public enum SsfTransmitterOperation {

    /**
     * Looking at streams: all of a transmitter, or one.
     */
    STREAM_READ("stream", "read"),

    /**
     * Pausing, disabling or enabling a stream (SSF 1.0, section 8.1.2).
     */
    STREAM_STATUS("stream", "status"),

    /**
     * Deleting a stream.
     */
    STREAM_DELETE("stream", "delete"),

    /**
     * Sending a verification event its receiver did not ask for (SSF 1.0, section
     * 8.1.4.1).
     */
    STREAM_VERIFY("stream", "verify"),

    /**
     * Pausing, disabling or deleting the streams whose receiver was not seen for the
     * inactivity timeout, ahead of the transmitter doing so by itself.
     */
    STREAM_EXPIRE("stream", "expire"),

    /**
     * Looking at the outbox: counts, and entries without their SETs.
     */
    OUTBOX_READ("outbox", "read"),

    /**
     * Queueing entries anew that were given up or delivered.
     */
    OUTBOX_RETRY("outbox", "retry"),

    /**
     * Removing entries of the outbox for good.
     */
    OUTBOX_DELETE("outbox", "delete");

    private final String resource;

    private final String action;

    SsfTransmitterOperation(String resource, String action) {
        this.resource = resource;
        this.action = action;
    }

    /**
     * @return the kind of thing the operation is about: {@code stream} or {@code outbox}
     */
    public String resource() {
        return this.resource;
    }

    /**
     * @return what is done with it: {@code read}, {@code delete}, ...
     */
    public String action() {
        return this.action;
    }

    /**
     * @return the two as one name, {@code stream:delete}: what a permission or an
     * authority of a framework is made of
     */
    public String value() {
        return this.resource + ":" + this.action;
    }

    /**
     * @return whether the operation changes nothing
     */
    public boolean isRead() {
        return "read".equals(this.action);
    }

}
