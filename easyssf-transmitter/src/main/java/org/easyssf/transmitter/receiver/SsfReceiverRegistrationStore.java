package org.easyssf.transmitter.receiver;

import java.util.List;
import java.util.Optional;

/**
 * Where the registrations of receivers are kept, for one transmitter or for several:
 * every operation names the issuer of the transmitter, and the name of a receiver and the
 * identifier of a client are unique for that transmitter only.
 *
 * <p>
 * It is asked from two sides. What authenticates a request asks with what the credentials
 * say, the client an access token was issued to for example, and learns which receiver
 * that is. The transmitter asks with the name of the receiver, and learns what its
 * streams may have.
 */
public interface SsfReceiverRegistrationStore {

    /**
     * @param issuer the issuer of the transmitter
     * @param name the name of the receiver
     * @return the registration of the receiver, empty if it has none
     */
    Optional<SsfReceiverRegistration> findByName(String issuer, String name);

    /**
     * @param issuer the issuer of the transmitter
     * @param clientId the identifier of an OAuth 2.0 client
     * @return the registration of the receiver that is this client, empty if none is
     */
    Optional<SsfReceiverRegistration> findByClientId(String issuer, String clientId);

    /**
     * @param issuer the issuer of the transmitter
     * @return the registrations of its receivers
     */
    List<SsfReceiverRegistration> findAll(String issuer);

    /**
     * Adds a registration, or replaces the one of that name.
     * @param issuer the issuer of the transmitter
     * @param registration the registration
     * @throws IllegalArgumentException if another receiver of the transmitter is the
     * client of this registration already
     */
    void save(String issuer, SsfReceiverRegistration registration);

    /**
     * Removes a registration. The streams of the receiver stay: it is a receiver as every
     * one that is not registered from then on.
     * @param issuer the issuer of the transmitter
     * @param name the name of the receiver
     * @return whether there was such a registration
     */
    boolean delete(String issuer, String name);

}
