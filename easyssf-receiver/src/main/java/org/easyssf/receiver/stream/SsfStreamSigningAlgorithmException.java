package org.easyssf.receiver.stream;

/**
 * Thrown when the receiver and the transmitter cannot agree on the algorithm the SETs of
 * a stream are signed with (proposed for SSF 1.1, openid/sharedsignals#355): the
 * transmitter supports none of the algorithms of the receiver, or returned the stream
 * with another algorithm than the one requested. Trying again does not help.
 */
public class SsfStreamSigningAlgorithmException extends SsfStreamException {

    public SsfStreamSigningAlgorithmException(String message) {
        super(message, 0, null);
    }

}
