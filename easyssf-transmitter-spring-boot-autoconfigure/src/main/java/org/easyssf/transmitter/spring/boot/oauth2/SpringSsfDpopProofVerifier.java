package org.easyssf.transmitter.spring.boot.oauth2;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import org.easyssf.transmitter.auth.oauth2.AccessTokenSsfReceiverAuthenticator.AccessToken;
import org.easyssf.transmitter.auth.oauth2.SsfDpopProofVerifier;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jwt.DPoPProofContext;
import org.springframework.security.oauth2.jwt.DPoPProofJwtDecoderFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Verifies a DPoP proof (RFC 9449, section 4.3) with the decoder of Spring Security,
 * which also remembers the proofs it has seen.
 */
public class SpringSsfDpopProofVerifier implements SsfDpopProofVerifier {

    private final JwtDecoderFactory<DPoPProofContext> decoders = new DPoPProofJwtDecoderFactory();

    @Override
    public Optional<Proof> verify(String proof, String method, String targetUri, AccessToken accessToken) {
        try {
            DPoPProofContext context = DPoPProofContext.withDPoPProof(proof)
                .method(method)
                .targetUri(targetUri)
                .accessToken(new BoundToken(accessToken))
                .build();
            Jwt verified = this.decoders.createDecoder(context).decode(proof);
            if (!(verified.getHeaders().get("jwk") instanceof Map<?, ?> jwk)) {
                return Optional.empty();
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> key = (Map<String, Object>) jwk;
            return Optional.of(new Proof(key, verified.getClaims()));
        }
        catch (JwtException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    /**
     * The access token as the decoder wants it: a token with claims, of which it reads
     * the key the token is bound to.
     */
    private record BoundToken(AccessToken accessToken) implements OAuth2Token, ClaimAccessor {

        @Override
        public String getTokenValue() {
            return this.accessToken.value();
        }

        @Override
        public Instant getIssuedAt() {
            return null;
        }

        @Override
        public Instant getExpiresAt() {
            return null;
        }

        @Override
        public Map<String, Object> getClaims() {
            return (this.accessToken.confirmation() != null) ? Map.of("cnf", this.accessToken.confirmation())
                    : Map.of();
        }

    }

}
