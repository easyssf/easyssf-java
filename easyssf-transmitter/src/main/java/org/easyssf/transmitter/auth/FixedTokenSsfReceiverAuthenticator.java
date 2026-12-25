package org.easyssf.transmitter.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.easyssf.core.support.SsfAssert;

/**
 * Knows one receiver by one bearer token (RFC 6750, section 2.1), at whichever
 * transmitter it is asked for: in an application with several transmitters bind it to the
 * one it is for with {@link SsfReceiverAuthenticator#forIssuer}.
 */
public class FixedTokenSsfReceiverAuthenticator implements SsfReceiverAuthenticator {

    private static final String BEARER = "Bearer ";

    private final String receiver;

    private final byte[] accessToken;

    private final SsfReceiverAccess access;

    /**
     * A receiver that may do everything.
     * @param receiver the name of the receiver
     * @param accessToken the bearer token the receiver sends
     */
    public FixedTokenSsfReceiverAuthenticator(String receiver, String accessToken) {
        this(receiver, accessToken, SsfReceiverAccess.MANAGE);
    }

    /**
     * @param receiver the name of the receiver
     * @param accessToken the bearer token the receiver sends
     * @param access what the receiver may do with it
     */
    public FixedTokenSsfReceiverAuthenticator(String receiver, String accessToken, SsfReceiverAccess access) {
        SsfAssert.hasText(receiver, "receiver must not be empty");
        SsfAssert.hasText(accessToken, "accessToken must not be empty");
        SsfAssert.notNull(access, "access must not be null");
        this.receiver = receiver;
        this.accessToken = accessToken.getBytes(StandardCharsets.UTF_8);
        this.access = access;
    }

    @Override
    public Result authenticate(SsfAuthenticationRequest request) {
        String authorizationHeader = request.authorization();
        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            return Result.missing();
        }
        if (!authorizationHeader.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return Result.rejected();
        }
        byte[] presented = authorizationHeader.substring(BEARER.length()).trim().getBytes(StandardCharsets.UTF_8);
        // compared in constant time
        return MessageDigest.isEqual(presented, this.accessToken) ? Result.of(this.receiver, this.access)
                : Result.rejected();
    }

}
