package org.easyssf.transmitter.spring.boot.oauth2;

import java.util.Map;

import org.easyssf.transmitter.auth.oauth2.SsfAccessTokenVerifier;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.util.Assert;

/**
 * Verifies the access tokens of an authorization server with a {@link JwtDecoder} of
 * Spring Security, the one a resource server verifies them with.
 */
public class JwtDecoderSsfAccessTokenVerifier implements SsfAccessTokenVerifier {

    private final JwtDecoder decoder;

    /**
     * @param decoder verifies the signature, the expiry and the issuer of a token
     */
    public JwtDecoderSsfAccessTokenVerifier(JwtDecoder decoder) {
        Assert.notNull(decoder, "decoder must not be null");
        this.decoder = decoder;
    }

    @Override
    public Map<String, Object> verify(String token) {
        try {
            return this.decoder.decode(token).getClaims();
        }
        catch (JwtException ex) {
            return null;
        }
    }

}
