package org.easyssf.transmitter.auth.oauth2;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;
import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The receivers that are clients of other authorization servers than this application: a
 * receiver calls the transmitter with an access token its authorization server issued to
 * its client, a JWT (RFC 9068), which the transmitter verifies as a resource server does,
 * with a {@link SsfAccessTokenVerifier} of the issuer. What a token has to be like says
 * {@link AccessTokenSsfReceiverAuthenticator}; on top of that:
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
 * <li><b>Whether the client got the token for itself</b> is told by its {@code sub},
 * which is the client then (RFC 9068, section 2.2). Authorization servers that show it in
 * another way are provided for with {@link #setClientTokenClaims(Map)}.</li>
 * </ul>
 *
 * A JWT is verified without asking its issuer: a token that was revoked is accepted until
 * it expires. Opaque tokens, and asking the issuer about every token, are what
 * {@link IntrospectionSsfReceiverAuthenticator} is for.
 */
public class IssuerSsfReceiverAuthenticator extends AccessTokenSsfReceiverAuthenticator {

    /**
     * The claims the client of a token is read from, in this order.
     */
    public static final List<String> DEFAULT_CLIENT_ID_CLAIMS = List.of("client_id", "azp");

    /**
     * How a token shows that the client got it for itself: its {@code sub} is the client
     * (RFC 9068, section 2.2).
     */
    public static final Map<String, String> DEFAULT_CLIENT_TOKEN_CLAIMS = Map.of("sub", "{client_id}");

    private static final Logger logger = LoggerFactory.getLogger(IssuerSsfReceiverAuthenticator.class);

    private final Map<Client, String> receivers;

    private final Function<String, SsfAccessTokenVerifier> verifiers;

    private final Map<String, SsfAccessTokenVerifier> verifiersByIssuer = new ConcurrentHashMap<>();

    /**
     * For how long an issuer whose tokens could not be verified is not asked again, by
     * default.
     */
    public static final Duration DEFAULT_FAILURE_PAUSE = Duration.ofSeconds(10);

    /**
     * when the tokens of an issuer could last not be verified, {@link System#nanoTime()}
     */
    private final Map<String, Long> failedAt = new ConcurrentHashMap<>();

    private volatile long failurePauseNanos = DEFAULT_FAILURE_PAUSE.toNanos();

    private List<String> audiences = List.of();

    private List<String> clientIdClaims = DEFAULT_CLIENT_ID_CLAIMS;

    private Map<String, String> clientTokenClaims = DEFAULT_CLIENT_TOKEN_CLAIMS;

    /**
     * @param receivers the names of the receivers, by the client each of them is
     * @param verifiers gives what verifies the access tokens of an issuer: signature,
     * expiry and that the token is of that issuer; asked once for every issuer, when the
     * first token of it comes
     */
    public IssuerSsfReceiverAuthenticator(Map<Client, String> receivers,
            Function<String, SsfAccessTokenVerifier> verifiers) {
        SsfAssert.notNull(receivers, "receivers must not be null");
        SsfAssert.notNull(verifiers, "verifiers must not be null");
        this.receivers = Map.copyOf(new LinkedHashMap<>(receivers));
        this.verifiers = verifiers;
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
     * {@link #DEFAULT_CLIENT_ID_CLAIMS} by default.
     */
    public void setClientIdClaims(List<String> clientIdClaims) {
        SsfAssert.notEmpty(clientIdClaims, "clientIdClaims must not be empty");
        this.clientIdClaims = List.copyOf(clientIdClaims);
    }

    /**
     * Sets how a token shows that the client got it for itself: the value one of these
     * claims has to have, by the name of the claim, with {@code {client_id}} for the
     * client and {@code {client_id:lowercase}} for it in lower case;
     * {@link #DEFAULT_CLIENT_TOKEN_CLAIMS} by default. Authorization servers do not agree
     * on it: Keycloak has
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
     * Sets for how long the tokens of an issuer are refused without asking, after what
     * verifies them could not be made, as its metadata could not be read;
     * {@link #DEFAULT_FAILURE_PAUSE} by default, zero to ask every time. The issuer of a
     * token is read before anything is verified, so without this pause everybody who
     * sends a token that names an authorization server that is away has the transmitter
     * call it, with every request.
     */
    public void setFailurePause(Duration failurePause) {
        SsfAssert.isTrue(failurePause != null && !failurePause.isNegative(), "failurePause must not be negative");
        this.failurePauseNanos = failurePause.toNanos();
    }

    @Override
    protected AccessToken accessToken(String token, SsfAuthenticationRequest request) {
        String issuer = extractIssuer(token);
        // only to find what verifies the token, which checks the issuer itself
        if (issuer == null || this.receivers.keySet().stream().noneMatch((client) -> client.issuer().equals(issuer))) {
            return null;
        }
        if (isPaused(issuer)) {
            return null;
        }
        // made once for an issuer, also when its first tokens come at the same moment:
        // the others wait here, and find the verifier, or the pause if it could not be
        // made, when it is their turn
        SsfAccessTokenVerifier verifier = this.verifiersByIssuer.computeIfAbsent(issuer, (name) -> {
            if (isPaused(name)) {
                return null;
            }
            try {
                SsfAccessTokenVerifier made = this.verifiers.apply(name);
                this.failedAt.remove(name);
                return made;
            }
            catch (RuntimeException ex) {
                // its metadata could not be read: nobody of it is let in, and it is not
                // asked again for a moment
                this.failedAt.put(name, System.nanoTime());
                logger.warn("Could not make what verifies the access tokens of " + name + ": " + SsfUris.reasonOf(ex));
                return null;
            }
        });
        if (verifier == null) {
            return null;
        }
        Map<String, Object> claims;
        try {
            claims = verifier.verify(token);
        }
        catch (RuntimeException ex) {
            // this token is refused and no other: a token is what anybody can send, and
            // what one of them brings about must not keep the receivers of its issuer out
            logger.warn(
                    "Could not verify an access token of " + SsfUris.forMessage(issuer) + ": " + SsfUris.reasonOf(ex));
            return null;
        }
        // the issuer is checked here as well, whatever the verifier made of it
        if (claims == null || claims.get("iss") == null || !issuer.equals(String.valueOf(claims.get("iss")))
                || !isForTheTransmitter(claims, request)) {
            return null;
        }
        String clientId = extractClientId(claims);
        if (clientId == null || !this.receivers.containsKey(new Client(issuer, clientId))) {
            return null;
        }
        return new AccessToken(token, clientId, scopes(extractScopes(claims)), isOfTheClient(claims, clientId),
                claims.get("cnf"));
    }

    private boolean isPaused(String issuer) {
        Long failed = this.failedAt.get(issuer);
        return failed != null && System.nanoTime() - failed < this.failurePauseNanos;
    }

    /**
     * @param claims the claims of the verified token
     */
    protected boolean isOfTheClient(Map<String, Object> claims, String clientId) {
        return SsfAccessTokenClaims.isOfTheClient(claims, clientId, this.clientTokenClaims);
    }

    protected List<String> extractScopes(Map<String, Object> claims) {
        return SsfAccessTokenClaims.scopes(claims);
    }

    protected String extractClientId(Map<String, Object> claims) {
        return SsfAccessTokenClaims.clientId(claims, this.clientIdClaims);
    }

    protected String extractIssuer(String token) {
        return SsfAccessTokenClaims.unverifiedIssuer(token);
    }

    /**
     * A client identifier is unique for its authorization server only: the receiver is
     * the one that was named with this issuer and this client, and its registration is
     * found by its name.
     */
    @Override
    protected Optional<SsfReceiverRegistration> registration(AccessToken accessToken,
            SsfAuthenticationRequest request) {
        String issuer = extractIssuer(accessToken.value());
        String receiver = this.receivers.get(new Client(issuer, accessToken.clientId()));
        Optional<SsfReceiverRegistration> registration = receiverRegistrations().findByName(request.issuer(), receiver);
        // a receiver that was named is one, also where nothing else is known of it
        return registration.or(() -> Optional.of(SsfReceiverRegistration.builder(receiver).build()));
    }

    private boolean isForTheTransmitter(Map<String, Object> claims, SsfAuthenticationRequest request) {
        List<String> expected = this.audiences.isEmpty() ? List.of(request.issuer()) : this.audiences;
        return extractAudience(claims).stream().anyMatch(expected::contains);
    }

    protected List<String> extractAudience(Map<String, Object> claims) {
        return SsfAccessTokenClaims.audience(claims);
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
            SsfAssert.hasText(issuer, "issuer must not be empty");
            SsfAssert.hasText(clientId, "clientId must not be empty");
        }

    }

}
