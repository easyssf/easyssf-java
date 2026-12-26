package org.easyssf.transmitter.spring.boot.oauth2;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.text.ParseException;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jwt.DPoPProofContext;
import org.springframework.security.oauth2.jwt.DPoPProofJwtDecoderFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.util.Assert;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWK;

/**
 * {@link SsfReceiverAuthenticator} for receivers that are OAuth 2.0 clients and call the
 * transmitter with an access token: what is the same wherever the token comes from. A
 * subclass says whose token it is,
 * {@link #accessToken(String, SsfAuthenticationRequest)}.
 *
 * <p>
 * <b>What the token allows</b> follows from its scopes (CAEP Interoperability Profile
 * 1.0, section 2.7): {@code ssf.manage} everything, {@code ssf.read} reading the
 * configuration and the status of streams and polling them. A token with neither is a
 * good token, but not for the transmitter: {@code 403}.
 *
 * <p>
 * <b>Whose token it is.</b> By default only a token of the client itself is accepted,
 * issued with the client credentials grant, and not one a user got for the client.
 *
 * <p>
 * <b>A token bound to its holder</b> is accepted from that holder only: one bound to a
 * client certificate (RFC 8705, {@code cnf.x5t#S256}) with that certificate in the TLS
 * handshake, one bound to a key (DPoP, RFC 9449, {@code cnf.jkt}) with the {@code DPoP}
 * scheme and a proof for the request. A token bound in a way that is not known here is
 * refused.
 *
 * <p>
 * <b>Which receiver the client is</b> says its {@link SsfReceiverRegistration}, found by
 * the client of the token: it gives the receiver its name and limits what it may do.
 */
public abstract class AccessTokenSsfReceiverAuthenticator implements SsfReceiverAuthenticator {

    /**
     * The scope for everything, CAEP Interoperability Profile 1.0, section 2.7.
     */
    public static final String DEFAULT_MANAGE_SCOPE = "ssf.manage";

    /**
     * The scope for reading, CAEP Interoperability Profile 1.0, section 2.7.
     */
    public static final String DEFAULT_READ_SCOPE = "ssf.read";

    private static final String BEARER = "Bearer";

    private static final String DPOP = "DPoP";

    /** RFC 8705, section 3.1 */
    private static final String CERTIFICATE_THUMBPRINT = "x5t#S256";

    /** RFC 9449, section 6.1 */
    private static final String KEY_THUMBPRINT = "jkt";

    private final JwtDecoderFactory<DPoPProofContext> dpopProofDecoders = new DPoPProofJwtDecoderFactory();

    private String manageScope = DEFAULT_MANAGE_SCOPE;

    private String readScope = DEFAULT_READ_SCOPE;

    private boolean clientCredentialsOnly = true;

    private SsfReceiverRegistrationStore receiverRegistrations = new InMemorySsfReceiverRegistrationStore();

    private boolean configuredClientsOnly = false;

    /**
     * Sets the scope that allows everything, {@value #DEFAULT_MANAGE_SCOPE} by default.
     */
    public void setManageScope(String manageScope) {
        Assert.hasText(manageScope, "manageScope must not be empty");
        this.manageScope = manageScope;
    }

    /**
     * Sets the scope that allows reading, {@value #DEFAULT_READ_SCOPE} by default.
     */
    public void setReadScope(String readScope) {
        Assert.hasText(readScope, "readScope must not be empty");
        this.readScope = readScope;
    }

    /**
     * Sets whether only a token of the client itself is accepted (client credentials
     * grant), {@code true} by default. With {@code false} a token a user got for the
     * client, with the authorization code grant for example, makes that client the
     * receiver as well.
     */
    public void setClientCredentialsOnly(boolean clientCredentialsOnly) {
        this.clientCredentialsOnly = clientCredentialsOnly;
    }

    /**
     * Sets where receivers are registered. A client that is registered there as a
     * receiver of the transmitter that is called has the name and at most the access of
     * its registration; a client that is not is a receiver of its client identifier, with
     * what its token allows.
     */
    public void setReceiverRegistrations(SsfReceiverRegistrationStore receiverRegistrations) {
        Assert.notNull(receiverRegistrations, "receiverRegistrations must not be null");
        this.receiverRegistrations = receiverRegistrations;
    }

    /**
     * Sets whether only the clients that are registered as receivers may call the
     * transmitter, {@code false} by default. A token of another client, with whatever
     * scopes, is then a good token that is not for the transmitter.
     */
    public void setConfiguredClientsOnly(boolean configuredClientsOnly) {
        this.configuredClientsOnly = configuredClientsOnly;
    }

    @Override
    public final Result authenticate(SsfAuthenticationRequest request) {
        String header = request.authorization();
        if (header == null || header.isBlank()) {
            return Result.missing();
        }
        int space = header.indexOf(' ');
        if (space < 0) {
            return Result.rejected();
        }
        String scheme = header.substring(0, space);
        String token = header.substring(space + 1).trim();
        boolean dpop = DPOP.equalsIgnoreCase(scheme);
        if ((!dpop && !BEARER.equalsIgnoreCase(scheme)) || token.isEmpty()) {
            return Result.rejected();
        }
        AccessToken accessToken = accessToken(token, request);
        if (accessToken == null || (this.clientCredentialsOnly && !accessToken.ofTheClient())
                || !isPresentedByItsHolder(accessToken, dpop, request)) {
            return Result.rejected();
        }
        SsfReceiverAccess access = access(accessToken.scopes());
        SsfReceiverRegistration registration = registration(accessToken, request).orElse(null);
        if (registration == null) {
            return Result.of(accessToken.clientId(), this.configuredClientsOnly ? SsfReceiverAccess.NONE : access);
        }
        // the less of what the token and the registration allow
        return Result.of(registration.name(),
                (access.compareTo(registration.access()) < 0) ? access : registration.access());
    }

    /**
     * Says what the token is, if it is a good one: verified, not expired, not revoked as
     * far as that can be known, and for a client that may be a receiver.
     * @param token the access token as it was sent
     * @param request the request it came with
     * @return the token, {@code null} if it is not accepted
     */
    protected abstract AccessToken accessToken(String token, SsfAuthenticationRequest request);

    /**
     * The registration of the receiver the client of the token is, by default the one
     * with that client at the transmitter that is called.
     */
    protected Optional<SsfReceiverRegistration> registration(AccessToken accessToken,
            SsfAuthenticationRequest request) {
        return this.receiverRegistrations.findByClientId(request.issuer(), accessToken.clientId());
    }

    /**
     * @return where receivers are registered
     */
    protected SsfReceiverRegistrationStore receiverRegistrations() {
        return this.receiverRegistrations;
    }

    private SsfReceiverAccess access(Set<String> scopes) {
        if (scopes.contains(this.manageScope)) {
            return SsfReceiverAccess.MANAGE;
        }
        return scopes.contains(this.readScope) ? SsfReceiverAccess.READ : SsfReceiverAccess.NONE;
    }

    /**
     * RFC 8705, section 3 and RFC 9449, section 7.1: a token that names its holder in
     * {@code cnf} is a token for that holder only, and a token that names none is a
     * bearer token.
     */
    private boolean isPresentedByItsHolder(AccessToken accessToken, boolean dpop, SsfAuthenticationRequest request) {
        if (accessToken.confirmation() == null) {
            // RFC 9449, section 7.1: the DPoP scheme is for tokens that are bound
            return !dpop;
        }
        if (!(accessToken.confirmation() instanceof Map<?, ?> confirmation) || confirmation.isEmpty()) {
            return false;
        }
        for (Object member : confirmation.keySet()) {
            if (!CERTIFICATE_THUMBPRINT.equals(member) && !KEY_THUMBPRINT.equals(member)) {
                // bound in a way that cannot be checked here
                return false;
            }
        }
        Object certificateThumbprint = confirmation.get(CERTIFICATE_THUMBPRINT);
        if (confirmation.containsKey(CERTIFICATE_THUMBPRINT) && !(certificateThumbprint instanceof String thumbprint
                && hasThumbprint(request.clientCertificate(), thumbprint))) {
            return false;
        }
        if (confirmation.containsKey(KEY_THUMBPRINT)) {
            return dpop && confirmation.get(KEY_THUMBPRINT) instanceof String thumbprint
                    && hasProof(accessToken, thumbprint, request);
        }
        return !dpop;
    }

    private static boolean hasThumbprint(X509Certificate certificate, String thumbprint) {
        if (certificate == null) {
            return false;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
            return MessageDigest.isEqual(
                    Base64.getUrlEncoder().withoutPadding().encodeToString(digest).getBytes(StandardCharsets.US_ASCII),
                    thumbprint.getBytes(StandardCharsets.US_ASCII));
        }
        catch (NoSuchAlgorithmException | CertificateEncodingException ex) {
            return false;
        }
    }

    /**
     * RFC 9449, section 7.1 with section 4.3: the request has one proof, made for its
     * method and URL and for this token, not seen before, and signed with the key the
     * token is bound to.
     */
    private boolean hasProof(AccessToken accessToken, String keyThumbprint, SsfAuthenticationRequest request) {
        String proof = request.header(DPOP);
        if (proof == null || proof.isBlank() || proof.contains(",")) {
            return false;
        }
        try {
            // without query and fragment, RFC 9449, section 4.2
            String targetUri = new URI(request.uri().getScheme(), request.uri().getRawAuthority(),
                    request.uri().getRawPath(), null, null)
                .toString();
            DPoPProofContext context = DPoPProofContext.withDPoPProof(proof)
                .method(request.method())
                .targetUri(targetUri)
                .accessToken(accessToken)
                .build();
            Jwt verified = this.dpopProofDecoders.createDecoder(context).decode(proof);
            // checked here as well, whatever the decoder makes of the token it was given
            Object jwk = verified.getHeaders().get("jwk");
            if (!(jwk instanceof Map<?, ?> key)) {
                return false;
            }
            @SuppressWarnings("unchecked")
            String thumbprint = JWK.parse((Map<String, Object>) key).computeThumbprint().toString();
            String tokenHash = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(accessToken.getTokenValue().getBytes(StandardCharsets.US_ASCII)));
            return thumbprint.equals(keyThumbprint) && tokenHash.equals(verified.getClaimAsString("ath"));
        }
        catch (JwtException | ParseException | JOSEException | NoSuchAlgorithmException | URISyntaxException
                | IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * The scopes of a token as a set, empty for none.
     */
    protected static Set<String> scopes(Collection<String> scopes) {
        return (scopes != null) ? Set.copyOf(scopes) : Set.of();
    }

    /**
     * An access token, as far as it matters here; a token with claims for what verifies a
     * DPoP proof against it.
     *
     * @param value the token as it was sent
     * @param clientId the client it was issued for
     * @param scopes its scopes
     * @param ofTheClient whether the client got it for itself
     * @param confirmation the {@code cnf} claim, {@code null} for a bearer token
     */
    public record AccessToken(
            String value,
            String clientId,
            Set<String> scopes,
            boolean ofTheClient,
            Object confirmation
    ) implements OAuth2Token, ClaimAccessor {

        @Override
        public String getTokenValue() {
            return this.value;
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
            return (this.confirmation != null) ? Map.of("cnf", this.confirmation) : Map.of();
        }

    }

}
