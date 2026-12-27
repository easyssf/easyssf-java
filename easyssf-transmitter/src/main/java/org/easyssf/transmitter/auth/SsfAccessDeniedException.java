package org.easyssf.transmitter.auth;

/**
 * Whoever calls may not do an operation on a transmitter, as its
 * {@link SsfTransmitterAuthorizer} says.
 */
public class SsfAccessDeniedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final SsfTransmitterOperation operation;

    public SsfAccessDeniedException(SsfTransmitterOperation operation, String message) {
        super(message);
        this.operation = operation;
    }

    /**
     * @return the operation that was refused
     */
    public SsfTransmitterOperation operation() {
        return this.operation;
    }

}
