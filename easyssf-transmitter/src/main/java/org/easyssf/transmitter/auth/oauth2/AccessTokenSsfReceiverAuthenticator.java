package org.easyssf.transmitter.auth.oauth2;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.text.ParseException;
import java.util.Base64;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.auth.SsfAuthenticationRequest;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;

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
 * scheme and a proof for the request, which a {@link SsfDpopProofVerifier} verifies. A
 * token bound in a way that is not known here is refused, and so is one bound to a key
 * where there is no such verifier.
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

    /**
     * The confirmation methods of the registry "JWT Confirmation Methods" (RFC 7800,
     * section 6.2) this class cannot check: a key or a reference to one (RFC 7800,
     * sections 3.2 to 3.5) and an OSCORE context (RFC 9203). A token that names one of
     * them is bound in a way that is not checked here, whatever else it names.
     */
    private static final Set<String> OTHER_CONFIRMATION_METHODS = Set.of("jwk", "jwe", "kid", "jku", "osc");

    private SsfDpopProofVerifier dpopProofVerifier;

    private String manageScope = DEFAULT_MANAGE_SCOPE;

    private String readScope = DEFAULT_READ_SCOPE;

    private boolean clientCredentialsOnly = true;

    private SsfReceiverRegistrationStore receiverRegistrations = new InMemorySsfReceiverRegistrationStore();

    private boolean configuredClientsOnly = false;

    /**
     * Sets the scope that allows everything, {@value #DEFAULT_MANAGE_SCOPE} by default.
     */
    public void setManageScope(String manageScope) {
        SsfAssert.hasText(manageScope, "manageScope must not be empty");
        this.manageScope = manageScope;
    }

    /**
     * Sets the scope that allows reading, {@value #DEFAULT_READ_SCOPE} by default.
     */
    public void setReadScope(String readScope) {
        SsfAssert.hasText(readScope, "readScope must not be empty");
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
        SsfAssert.notNull(receiverRegistrations, "receiverRegistrations must not be null");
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

    /**
     * Sets what verifies the DPoP proof of a request (RFC 9449). Without it, which is the
     * default, a token that is bound to a key is refused.
     */
    public void setDpopProofVerifier(SsfDpopProofVerifier dpopProofVerifier) {
        SsfAssert.notNull(dpopProofVerifier, "dpopProofVerifier must not be null");
        this.dpopProofVerifier = dpopProofVerifier;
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
        // bound in a way that cannot be checked here: by another confirmation method than
        // the two, or by none that is known. A member that is no confirmation method
        // says nothing of the holder and is left aside: Keycloak names what a jkt is for
        // next to it ("kc-jkt-type": "DPoP")
        if (confirmation.keySet().stream().anyMatch(OTHER_CONFIRMATION_METHODS::contains)
                || (!confirmation.containsKey(CERTIFICATE_THUMBPRINT) && !confirmation.containsKey(KEY_THUMBPRINT))) {
            return false;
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
        if (this.dpopProofVerifier == null || proof == null || proof.isBlank() || proof.contains(",")) {
            return false;
        }
        try {
            // without query and fragment, RFC 9449, section 4.2. As it was sent: a path
            // that is put through a URI once more has its escapes escaped, and the proof
            // of a request below a tenant with %2F in its path would never fit
            URI uri = request.uri();
            if (uri.getScheme() == null || uri.getRawAuthority() == null) {
                return false;
            }
            String targetUri = uri.getScheme() + "://" + uri.getRawAuthority()
                    + ((uri.getRawPath() != null) ? uri.getRawPath() : "");
            SsfDpopProofVerifier.Proof verified = this.dpopProofVerifier
                .verify(proof, request.method(), targetUri, accessToken)
                .orElse(null);
            // checked here, whatever the verifier makes of the token it was given
            if (verified == null || verified.jwk() == null || verified.claims() == null) {
                return false;
            }
            String thumbprint = JWK.parse(verified.jwk()).computeThumbprint().toString();
            String tokenHash = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(accessToken.value().getBytes(StandardCharsets.US_ASCII)));
            return thumbprint.equals(keyThumbprint) && tokenHash.equals(verified.claims().get("ath"));
        }
        catch (ParseException | JOSEException | NoSuchAlgorithmException | IllegalArgumentException ex) {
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
     * An access token, as far as it matters here.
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
    ) {
    }

}
