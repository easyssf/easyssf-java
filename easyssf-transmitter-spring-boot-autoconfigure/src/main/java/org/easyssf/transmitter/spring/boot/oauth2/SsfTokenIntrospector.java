package org.easyssf.transmitter.spring.boot.oauth2;

import java.util.Map;

/**
 * Asks an authorization server what an access token is (OAuth 2.0 Token Introspection,
 * RFC 7662). Implement it where the introspection endpoint wants the transmitter to
 * authenticate in another way than {@link HttpSsfTokenIntrospector} does.
 */
@FunctionalInterface
public interface SsfTokenIntrospector {

    /**
     * @param token the access token as the receiver sent it
     * @return the members of the introspection response (RFC 7662, section 2.2), of which
     * {@code active} says whether the token is good
     * @throws RuntimeException if the authorization server gave no answer that can be
     * read; the token is refused then
     */
    Map<String, Object> introspect(String token);

}
