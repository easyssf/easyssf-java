package org.easyssf.transmitter.auth.oauth2;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The receivers that are clients of one other authorization server, which is asked about
 * every access token (OAuth 2.0 Token Introspection, RFC 7662): a token may be opaque,
 * and one that was revoked is refused from then on. What a token has to be like says
 * {@link AccessTokenSsfReceiverAuthenticator}; on top of that, as for
 * {@link IssuerSsfReceiverAuthenticator}:
 *
 * <ul>
 * <li><b>The token has to be active</b> (RFC 7662, section 2.2), and not expired or not
 * yet valid where the response says when ({@code exp}, {@code nbf}). A response that
 * names an issuer has to name this one.</li>
 * <li><b>The client has to be one of a receiver</b>, read from {@code client_id} of the
 * response, or the claims that are set.</li>
 * <li><b>The token has to be for the transmitter</b>: the {@code aud} of the response has
 * to name the transmitter that is called, by its issuer, or one of the audiences that are
 * set. An authorization server that leaves {@code aud} out of its response gets no
 * receiver in.</li>
 * </ul>
 *
 * <p>
 * <b>Which tokens are shown to the authorization server.</b> Introspection hands the
 * token to the authorization server, and a token of another one is none of its business
 * (RFC 7662, section 4). A JWT says who issued it and is shown only to that issuer; an
 * opaque token says nothing, so with several authorization servers that are asked it is
 * shown to each in turn until one knows it.
 *
 * <p>
 * <b>Every request is a call</b> to the authorization server unless answers are kept,
 * {@link #setCacheDuration(Duration)}: an active token is then not asked about again for
 * that long, and a token that was revoked is accepted for that long at most.
 *
 * <p>
 * A fault of the call refuses the token: nobody is let in on an answer that did not come.
 */
public class IntrospectionSsfReceiverAuthenticator extends AccessTokenSsfReceiverAuthenticator {

    private static final Logger logger = LoggerFactory.getLogger(IntrospectionSsfReceiverAuthenticator.class);

    /** Answers kept at most; more than that is a flood of tokens, not receivers. */
    private static final int MAX_CACHED = 10_000;

    private final String issuer;

    private final Map<String, String> receivers;

    private final SsfTokenIntrospector introspector;

    private final Map<String, Answer> cache = new ConcurrentHashMap<>();

    private List<String> audiences = List.of();

    private List<String> clientIdClaims = IssuerSsfReceiverAuthenticator.DEFAULT_CLIENT_ID_CLAIMS;

    private Map<String, String> clientTokenClaims = IssuerSsfReceiverAuthenticator.DEFAULT_CLIENT_TOKEN_CLAIMS;

    private Duration cacheDuration = Duration.ZERO;

    private Clock clock = Clock.systemUTC();

    /**
     * @param issuer the issuer of the authorization server, what {@code iss} of its
     * tokens is
     * @param receivers the names of the receivers, by the identifier of the client each
     * of them is at that authorization server
     * @param introspector asks the authorization server
     */
    public IntrospectionSsfReceiverAuthenticator(String issuer, Map<String, String> receivers,
            SsfTokenIntrospector introspector) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(receivers, "receivers must not be null");
        SsfAssert.notNull(introspector, "introspector must not be null");
        this.issuer = issuer;
        this.receivers = Map.copyOf(new LinkedHashMap<>(receivers));
        this.introspector = introspector;
    }

    /**
     * Sets what the {@code aud} of a token has to name one of. Empty, which is the
     * default, for the issuer of the transmitter that is called.
     */
    public void setAudiences(List<String> audiences) {
        SsfAssert.notNull(audiences, "audiences must not be null");
        this.audiences = List.copyOf(audiences);
    }

    /**
     * Sets the claims the client of a token is read from, the first that is there;
     * {@link IssuerSsfReceiverAuthenticator#DEFAULT_CLIENT_ID_CLAIMS} by default.
     */
    public void setClientIdClaims(List<String> clientIdClaims) {
        SsfAssert.notEmpty(clientIdClaims, "clientIdClaims must not be empty");
        this.clientIdClaims = List.copyOf(clientIdClaims);
    }

    /**
     * Sets how a token shows that the client got it for itself: the value one of these
     * claims has to have, by the name of the claim, with {@code {client_id}} for the
     * client and {@code {client_id:lowercase}} for it in lower case;
     * {@link IssuerSsfReceiverAuthenticator#DEFAULT_CLIENT_TOKEN_CLAIMS} by default.
     * Authorization servers do not agree on it: Keycloak has
     * {@code preferred_username=service-account-{client_id:lowercase}} in a JWT and the
     * same as {@code username} in an introspection response, others
     * {@code gty=client-credentials}.
     */
    public void setClientTokenClaims(Map<String, String> clientTokenClaims) {
        SsfAssert.isTrue(clientTokenClaims != null && !clientTokenClaims.isEmpty(),
                "clientTokenClaims must not be empty");
        this.clientTokenClaims = Map.copyOf(clientTokenClaims);
    }

    /**
     * Sets how long the answer for an active token is kept, and never beyond its
     * {@code exp}; zero, which is the default, for asking every time. It is also how long
     * a revoked token is still accepted.
     */
    public void setCacheDuration(Duration cacheDuration) {
        SsfAssert.isTrue(cacheDuration != null && !cacheDuration.isNegative(), "cacheDuration must not be negative");
        this.cacheDuration = cacheDuration;
    }

    /**
     * Sets the clock expiry is told by, the system clock by default.
     */
    public void setClock(Clock clock) {
        SsfAssert.notNull(clock, "clock must not be null");
        this.clock = clock;
    }

    @Override
    protected AccessToken accessToken(String token, SsfAuthenticationRequest request) {
        String issuerOfJwt = SsfAccessTokenClaims.unverifiedIssuer(token);
        if (issuerOfJwt != null && !this.issuer.equals(issuerOfJwt)) {
            // RFC 7662, section 4: not shown to an authorization server it is not of
            return null;
        }
        Map<String, Object> claims = activeClaims(token);
        if (claims == null || !isForTheTransmitter(claims, request)) {
            return null;
        }
        String clientId = SsfAccessTokenClaims.clientId(claims, this.clientIdClaims);
        if (clientId == null || !this.receivers.containsKey(clientId)) {
            return null;
        }
        return new AccessToken(token, clientId, scopes(SsfAccessTokenClaims.scopes(claims)),
                SsfAccessTokenClaims.isOfTheClient(claims, clientId, this.clientTokenClaims), claims.get("cnf"));
    }

    /**
     * A client identifier is unique for its authorization server only: the receiver is
     * the one that was named with this client, and its registration is found by its name.
     */
    @Override
    protected Optional<SsfReceiverRegistration> registration(AccessToken accessToken,
            SsfAuthenticationRequest request) {
        String receiver = this.receivers.get(accessToken.clientId());
        Optional<SsfReceiverRegistration> registration = receiverRegistrations().findByName(request.issuer(), receiver);
        // a receiver that was named is one, also where nothing else is known of it
        return registration.or(() -> Optional.of(SsfReceiverRegistration.builder(receiver).build()));
    }

    /**
     * @return what the authorization server says of the token if it is a good one of it,
     * from the answers that are kept or by asking; {@code null} otherwise
     */
    private Map<String, Object> activeClaims(String token) {
        Instant now = this.clock.instant();
        boolean cached = !this.cacheDuration.isZero();
        String key = cached ? hash(token) : null;
        if (cached) {
            Answer answer = this.cache.get(key);
            if (answer != null && now.isBefore(answer.until())) {
                return answer.claims();
            }
        }
        Map<String, Object> claims;
        try {
            claims = this.introspector.introspect(token);
        }
        catch (RuntimeException ex) {
            logger.warn("Could not introspect an access token at " + this.issuer + ": " + SsfUris.reasonOf(ex));
            return null;
        }
        // RFC 7662, section 2.2: active is a boolean, and the one member that is required
        if (claims == null || !Boolean.TRUE.equals(claims.get("active"))) {
            return null;
        }
        Instant expiresAt = instant(claims.get("exp"));
        Instant notBefore = instant(claims.get("nbf"));
        Object issuerOfResponse = claims.get("iss");
        if ((claims.containsKey("exp") && (expiresAt == null || !now.isBefore(expiresAt)))
                || (claims.containsKey("nbf") && (notBefore == null || now.isBefore(notBefore)))
                || (issuerOfResponse != null && !this.issuer.equals(issuerOfResponse))) {
            return null;
        }
        if (cached) {
            Instant until = now.plus(this.cacheDuration);
            keep(key, new Answer(claims, (expiresAt != null && expiresAt.isBefore(until)) ? expiresAt : until), now);
        }
        return claims;
    }

    private void keep(String key, Answer answer, Instant now) {
        if (this.cache.size() >= MAX_CACHED) {
            this.cache.values().removeIf((kept) -> !now.isBefore(kept.until()));
            if (this.cache.size() >= MAX_CACHED) {
                this.cache.clear();
            }
        }
        this.cache.put(key, answer);
    }

    private boolean isForTheTransmitter(Map<String, Object> claims, SsfAuthenticationRequest request) {
        List<String> expected = this.audiences.isEmpty() ? List.of(request.issuer()) : this.audiences;
        return SsfAccessTokenClaims.audience(claims).stream().anyMatch(expected::contains);
    }

    /**
     * RFC 7662, section 2.2: seconds since the epoch, as in a JWT.
     */
    private static Instant instant(Object seconds) {
        return (seconds instanceof Number number) ? Instant.ofEpochSecond(number.longValue()) : null;
    }

    /**
     * The key an answer is kept under: not the token, which nothing here has to hold
     * longer than its request.
     */
    private static String hash(String token) {
        try {
            return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record Answer(
            Map<String, Object> claims,
            Instant until
    ) {
    }

}
