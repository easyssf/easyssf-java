package org.easyssf.transmitter.auth;

/**
 * What a receiver may do at a transmitter, as the CAEP Interoperability Profile 1.0,
 * section 2.7 divides it between the scopes {@code ssf.read} and {@code ssf.manage}. Each
 * level includes the ones before it.
 */
public enum SsfReceiverAccess {

    /**
     * Nothing: the receiver is known, but its credentials are for something else. Its
     * requests are answered with {@code 403}.
     */
    NONE,

    /**
     * Read the configuration and the status of its streams ({@code ssf.read}), and poll
     * them: getting the events of a stream changes nothing a receiver is asked about.
     */
    READ,

    /**
     * Everything: also create, change and delete streams, change their status, add and
     * remove subjects, and ask for verification ({@code ssf.manage}).
     */
    MANAGE;

    /**
     * @return whether a receiver with this access may do what needs the given one
     */
    public boolean allows(SsfReceiverAccess required) {
        return this != NONE && compareTo(required) >= 0;
    }

}
