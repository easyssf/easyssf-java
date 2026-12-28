package org.easyssf.transmitter.spring.boot.oauth2;

import java.text.ParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.nimbusds.jwt.JWTParser;

/**
 * Reads what the transmitter asks of an access token from its claims, which are the same
 * in a JWT (RFC 9068) and in the answer of an introspection endpoint (RFC 7662, section
 * 2.2), and which authorization servers do not agree on.
 */
final class SsfAccessTokenClaims {

    private SsfAccessTokenClaims() {
    }

    /**
     * @return the client the token was issued to, from the first of the given claims that
     * is there; {@code null} if none is
     */
    static String clientId(Map<String, Object> claims, List<String> names) {
        for (String name : names) {
            if (claims.get(name) instanceof String clientId && !clientId.isBlank()) {
                return clientId;
            }
        }
        return null;
    }

    /**
     * Whether the client got the token for itself, which authorization servers show in
     * ways of their own: it is the client's own if one of the given claims has the value
     * that is expected of it.
     * @param expected the value by the name of its claim, in which {@code {client_id}}
     * stands for the client and {@code {client_id:lowercase}} for the client in lower
     * case
     */
    static boolean isOfTheClient(Map<String, Object> claims, String clientId, Map<String, String> expected) {
        for (Map.Entry<String, String> claim : expected.entrySet()) {
            String value = claim.getValue()
                .replace("{client_id:lowercase}", clientId.toLowerCase(Locale.ROOT))
                .replace("{client_id}", clientId);
            if (value.equals(claims.get(claim.getKey()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code scope} as one string (RFC 9068, section 2.2.3; RFC 7662, section 2.2) or as
     * an array, or {@code scp}.
     */
    static List<String> scopes(Map<String, Object> claims) {
        for (String claim : List.of("scope", "scp")) {
            Object value = claims.get(claim);
            if (value instanceof String scopes) {
                return scopes.isBlank() ? List.of() : List.of(scopes.trim().split("\\s+"));
            }
            if (value instanceof List<?> scopes) {
                return scopes.stream().map(String::valueOf).toList();
            }
        }
        return List.of();
    }

    /**
     * {@code aud} as one string or as an array (RFC 7519, section 4.1.3), empty if there
     * is none.
     */
    static List<String> audience(Map<String, Object> claims) {
        Object value = claims.get("aud");
        if (value instanceof String audience) {
            return List.of(audience);
        }
        if (value instanceof List<?> audience) {
            return audience.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    /**
     * @return the {@code iss} of a token that is a JWT, not verified; {@code null} for a
     * token that is none, an opaque one, or that names no issuer
     */
    static String unverifiedIssuer(String token) {
        try {
            return JWTParser.parse(token).getJWTClaimsSet().getIssuer();
        }
        catch (ParseException ex) {
            return null;
        }
    }

}
