package org.easyssf.transmitter.spring.boot.oauth2;

import java.text.ParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.util.Assert;

import com.nimbusds.jwt.JWTParser;

/**
 * The receivers that are clients of other authorization servers than this application: a
 * receiver calls the transmitter with an access token its authorization server issued to
 * its client, a JWT (RFC 9068), which the transmitter verifies as a resource server does.
 * What a token has to be like says {@link AccessTokenSsfReceiverAuthenticator}; on top of
 * that:
 *
 * <ul>
 * <li><b>The issuer and the client have to be ones of a receiver.</b> Nobody is a
 * receiver here that is not named, with the issuer of its tokens and its client, see
 * {@link Client}.</li>
 * <li><b>The token has to be for the transmitter.</b> Its {@code aud} has to name the
 * transmitter that is called, by its issuer, or one of the audiences that are set.
 * Without that every token the client ever got from its authorization server, for
 * whatever API, would open the transmitter.</li>
 * <li><b>The client</b> is read from the claim {@code client_id} (RFC 9068, section 2.2)
 * or {@code azp}, or the claims that are set: authorization servers do not agree on
 * it.</li>
 * <li><b>Whether the client got the token for itself</b> cannot always be told from a
 * JWT. It is taken for the client's own if its {@code sub} is the client, its {@code gty}
 * is {@code client-credentials}, or its {@code preferred_username} is
 * {@code service-account-} and the client, as Keycloak has it. Where an authorization
 * server shows it in another way, {@link #setClientCredentialsOnly(boolean)} has to be
 * switched off.</li>
 * </ul>
 *
 * A JWT is verified without asking its issuer: a token that was revoked is accepted until
 * it expires. Opaque tokens are not supported.
 */
public class IssuerSsfReceiverAuthenticator extends AccessTokenSsfReceiverAuthenticator {

    /**
     * The claims the client of a token is read from, in this order.
     */
    public static final List<String> DEFAULT_CLIENT_ID_CLAIMS = List.of("client_id", "azp");

    private static final Log logger = LogFactory.getLog(IssuerSsfReceiverAuthenticator.class);

    private final Map<Client, String> receivers;

    private final Function<String, JwtDecoder> decoders;

    private final Map<String, JwtDecoder> decodersByIssuer = new ConcurrentHashMap<>();

    private List<String> audiences = List.of();

    private List<String> clientIdClaims = DEFAULT_CLIENT_ID_CLAIMS;

    /**
     * @param receivers the names of the receivers, by the client each of them is
     * @param decoders gives what verifies the access tokens of an issuer: signature,
     * expiry and that the token is of that issuer; asked once for every issuer, when the
     * first token of it comes
     */
    public IssuerSsfReceiverAuthenticator(Map<Client, String> receivers, Function<String, JwtDecoder> decoders) {
        Assert.notNull(receivers, "receivers must not be null");
        Assert.notNull(decoders, "decoders must not be null");
        this.receivers = Map.copyOf(new LinkedHashMap<>(receivers));
        this.decoders = decoders;
    }

    /**
     * Sets what the {@code aud} of a token has to name one of. Empty, which is the
     * default, for the issuer of the transmitter that is called.
     */
    public void setAudiences(List<String> audiences) {
        Assert.notNull(audiences, "audiences must not be null");
        this.audiences = List.copyOf(audiences);
    }

    /**
     * Sets the claims the client of a token is read from, the first that is there;
     * {@link #DEFAULT_CLIENT_ID_CLAIMS} by default.
     */
    public void setClientIdClaims(List<String> clientIdClaims) {
        Assert.notEmpty(clientIdClaims, "clientIdClaims must not be empty");
        this.clientIdClaims = List.copyOf(clientIdClaims);
    }

    @Override
    protected AccessToken accessToken(String token, SsfAuthenticationRequest request) {
        String issuer = unverifiedIssuer(token);
        // only to find what verifies the token, which checks the issuer itself
        if (issuer == null || this.receivers.keySet().stream().noneMatch((client) -> client.issuer().equals(issuer))) {
            return null;
        }
        Jwt jwt;
        try {
            jwt = this.decodersByIssuer.computeIfAbsent(issuer, this.decoders).decode(token);
        }
        catch (JwtException ex) {
            return null;
        }
        catch (RuntimeException ex) {
            // its metadata or its keys could not be read: nobody of it is let in
            logger.warn("Could not verify an access token of " + issuer + ": " + ex.getMessage());
            return null;
        }
        if (jwt.getIssuer() == null || !issuer.equals(jwt.getIssuer().toString())
                || !isForTheTransmitter(jwt, request)) {
            return null;
        }
        String clientId = clientId(jwt);
        if (clientId == null || !this.receivers.containsKey(new Client(issuer, clientId))) {
            return null;
        }
        return new AccessToken(token, clientId, scopes(scopesOf(jwt)), isOfTheClient(jwt, clientId),
                jwt.getClaim("cnf"));
    }

    /**
     * A client identifier is unique for its authorization server only: the receiver is
     * the one that was named with this issuer and this client, and its registration is
     * found by its name.
     */
    @Override
    protected Optional<SsfReceiverRegistration> registration(AccessToken accessToken,
            SsfAuthenticationRequest request) {
        String issuer = unverifiedIssuer(accessToken.getTokenValue());
        String receiver = this.receivers.get(new Client(issuer, accessToken.clientId()));
        Optional<SsfReceiverRegistration> registration = receiverRegistrations().findByName(request.issuer(), receiver);
        // a receiver that was named is one, also where nothing else is known of it
        return registration.or(() -> Optional.of(SsfReceiverRegistration.builder(receiver).build()));
    }

    private boolean isForTheTransmitter(Jwt jwt, SsfAuthenticationRequest request) {
        List<String> audience = jwt.getAudience();
        if (audience == null) {
            return false;
        }
        List<String> expected = this.audiences.isEmpty() ? List.of(request.issuer()) : this.audiences;
        return audience.stream().anyMatch(expected::contains);
    }

    private String clientId(Jwt jwt) {
        for (String claim : this.clientIdClaims) {
            String clientId = jwt.getClaimAsString(claim);
            if (clientId != null && !clientId.isBlank()) {
                return clientId;
            }
        }
        return null;
    }

    private static boolean isOfTheClient(Jwt jwt, String clientId) {
        String grantType = jwt.getClaimAsString("gty");
        String username = jwt.getClaimAsString("preferred_username");
        return clientId.equals(jwt.getSubject())
                || (grantType != null && grantType.replace('_', '-').equals("client-credentials"))
                || ("service-account-" + clientId.toLowerCase(Locale.ROOT)).equals(username);
    }

    /**
     * {@code scope} as one string (RFC 9068, section 2.2.3) or as an array, or
     * {@code scp}.
     */
    private static List<String> scopesOf(Jwt jwt) {
        for (String claim : List.of("scope", "scp")) {
            Object value = jwt.getClaim(claim);
            if (value instanceof String scopes) {
                return List.of(scopes.trim().split("\\s+"));
            }
            if (value instanceof List<?> scopes) {
                return scopes.stream().map(String::valueOf).toList();
            }
        }
        return List.of();
    }

    private static String unverifiedIssuer(String token) {
        try {
            return JWTParser.parse(token).getJWTClaimsSet().getIssuer();
        }
        catch (ParseException ex) {
            return null;
        }
    }

    /**
     * A client of an authorization server.
     *
     * @param issuer the issuer of the authorization server, the {@code iss} of its tokens
     * @param clientId the identifier of the client there
     */
    public record Client(
            String issuer,
            String clientId
    ) {

        public Client {
            Assert.hasText(issuer, "issuer must not be empty");
            Assert.hasText(clientId, "clientId must not be empty");
        }

    }

}
