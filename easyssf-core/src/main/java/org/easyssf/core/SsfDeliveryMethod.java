package org.easyssf.core;

/**
 * How SETs get from the transmitter to the receiver.
 */
public enum SsfDeliveryMethod {

    /**
     * The transmitter sends SETs to an endpoint of the receiver (RFC 8935).
     */
    PUSH("urn:ietf:rfc:8935", "https://schemas.openid.net/secevent/risc/delivery-method/push"),

    /**
     * The receiver fetches SETs from an endpoint of the transmitter (RFC 8936).
     */
    POLL("urn:ietf:rfc:8936", "https://schemas.openid.net/secevent/risc/delivery-method/poll");

    private final String uri;

    private final String legacyUri;

    SsfDeliveryMethod(String uri, String legacyUri) {
        this.uri = uri;
        this.legacyUri = legacyUri;
    }

    /**
     * The identifier of the delivery method in a stream configuration.
     */
    public String uri() {
        return this.uri;
    }

    /**
     * @return the name of the delivery method in the drafts before SSF 1.0 (the SSE
     * framework, {@link SsfProfile#SSE_CAEP}), which took it from RISC
     */
    public String legacyUri() {
        return this.legacyUri;
    }

    /**
     * @param uri the {@code method} of a delivery
     * @return the delivery method of that name, of SSF 1.0 or of the drafts before it;
     * {@code null} if it is neither
     */
    public static SsfDeliveryMethod fromUri(String uri) {
        for (SsfDeliveryMethod deliveryMethod : values()) {
            if (deliveryMethod.uri.equals(uri) || deliveryMethod.legacyUri.equals(uri)) {
                return deliveryMethod;
            }
        }
        return null;
    }

}
