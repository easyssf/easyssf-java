package org.easyssf.transmitter.auth.oauth2;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.easyssf.core.support.SsfAssert;
import org.easyssf.transmitter.auth.oauth2.AccessTokenSsfReceiverAuthenticator.AccessToken;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * Verifies a DPoP proof with Nimbus JOSE + JWT, by the rules of RFC 9449, section 4.3,
 * for an application or an integration that has no verification of its own; the Spring
 * Boot starter uses the one of Spring Security. A proof is accepted if
 * <ul>
 * <li>it is a signed JWT of the type {@code dpop+jwt};</li>
 * <li>its algorithm is an RSA or EC signature, and no symmetric one or none;</li>
 * <li>its header has the public key as {@code jwk}, an RSA key of 2048 bits or more or an
 * EC key, without the private part, and its signature verifies with that key;</li>
 * <li>it has {@code jti}, {@code htm}, {@code htu} and {@code iat};</li>
 * <li>{@code htm} is the method of the request and {@code htu} its URL without query and
 * fragment, compared as RFC 3986, section 6.2 normalizes them: scheme and host whatever
 * their case, the default port named or not;</li>
 * <li>it was made in the last minute, or as long as is set, and not in the future by more
 * than that;</li>
 * <li>it was not used before, as the {@link SsfDpopProofStore} remembers.</li>
 * </ul>
 *
 * Whether the key is the one the access token is bound to ({@code cnf.jkt}) and whether
 * the proof is for that token ({@code ath}) is checked by
 * {@link AccessTokenSsfReceiverAuthenticator} from what this returns. The transmitter
 * gives out no nonce (RFC 9449, section 8), so a {@code nonce} in a proof is not looked
 * at.
 */
public final class NimbusSsfDpopProofVerifier implements SsfDpopProofVerifier {

    /**
     * For how long a proof is accepted after it was made, by default.
     */
    public static final Duration DEFAULT_MAX_AGE = Duration.ofSeconds(60);

    /** a proof is a small JWT with a key in its header; what is larger is none */
    private static final int MAX_PROOF_LENGTH = 16 * 1024;

    private static final int MIN_RSA_KEY_SIZE = 2048;

    /** RFC 9449, section 4.2 */
    private static final JOSEObjectType PROOF_TYPE = new JOSEObjectType("dpop+jwt");

    private static final Set<JWSAlgorithm> ALGORITHMS;

    static {
        Set<JWSAlgorithm> algorithms = new LinkedHashSet<>(JWSAlgorithm.Family.RSA);
        algorithms.addAll(JWSAlgorithm.Family.EC);
        ALGORITHMS = Set.copyOf(algorithms);
    }

    private final SsfDpopProofStore proofs;

    private final InstantSource clock;

    private final Duration maxAge;

    /**
     * A verifier that remembers the proofs it has seen in memory.
     */
    public NimbusSsfDpopProofVerifier() {
        this(new InMemorySsfDpopProofStore(), InstantSource.system(), DEFAULT_MAX_AGE);
    }

    /**
     * @param proofs remembers the proofs that were used
     */
    public NimbusSsfDpopProofVerifier(SsfDpopProofStore proofs) {
        this(proofs, InstantSource.system(), DEFAULT_MAX_AGE);
    }

    /**
     * @param proofs remembers the proofs that were used
     * @param clock tells the time
     * @param maxAge for how long a proof is accepted after it was made, and how far in
     * the future its {@code iat} may be, as clocks differ
     */
    public NimbusSsfDpopProofVerifier(SsfDpopProofStore proofs, InstantSource clock, Duration maxAge) {
        SsfAssert.notNull(proofs, "proofs must not be null");
        SsfAssert.notNull(clock, "clock must not be null");
        SsfAssert.isTrue(maxAge != null && maxAge.isPositive(), "maxAge must be positive");
        this.proofs = proofs;
        this.clock = clock;
        this.maxAge = maxAge;
    }

    @Override
    public Optional<Proof> verify(String proof, String method, String targetUri, AccessToken accessToken) {
        if (proof == null || proof.length() > MAX_PROOF_LENGTH || method == null || targetUri == null) {
            return Optional.empty();
        }
        try {
            SignedJWT jwt = SignedJWT.parse(proof.trim());
            JWSAlgorithm algorithm = jwt.getHeader().getAlgorithm();
            JWK key = jwt.getHeader().getJWK();
            if (!PROOF_TYPE.equals(jwt.getHeader().getType()) || !ALGORITHMS.contains(algorithm) || key == null
                    || key.isPrivate()) {
                return Optional.empty();
            }
            JWSVerifier verifier = verifier(key);
            if (verifier == null || !verifier.supportedJWSAlgorithms().contains(algorithm) || !jwt.verify(verifier)) {
                return Optional.empty();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            String jti = claims.getJWTID();
            Date issuedAt = claims.getIssueTime();
            if (jti == null || jti.isBlank() || issuedAt == null || !method.equals(claims.getStringClaim("htm"))
                    || !isSameUri(claims.getStringClaim("htu"), targetUri)) {
                return Optional.empty();
            }
            Instant now = this.clock.instant();
            Instant made = issuedAt.toInstant();
            if (made.isBefore(now.minus(this.maxAge)) || made.isAfter(now.plus(this.maxAge))) {
                return Optional.empty();
            }
            // the key of the token, where the token names one: checked by the
            // authenticator as well, and here so that nobody fills the memory of proofs
            // with proofs of keys of their own
            if (accessToken != null && accessToken.confirmation() instanceof Map<?, ?> confirmation
                    && confirmation.get("jkt") instanceof String keyThumbprint
                    && !keyThumbprint.equals(key.computeThumbprint().toString())) {
                return Optional.empty();
            }
            // last, so that only a proof that is good otherwise is remembered; until it
            // is too old to be accepted anyway
            if (!this.proofs.firstUse(proofId(jti, key), made.plus(this.maxAge).plusSeconds(1))) {
                return Optional.empty();
            }
            return Optional.of(new Proof(key.toJSONObject(), claims.toJSONObject()));
        }
        catch (ParseException | JOSEException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    /**
     * RFC 9449, section 4.3, check 5 and 7: an asymmetric key, which an RSA or an EC key
     * is, and the signature it makes.
     */
    private static JWSVerifier verifier(JWK key) throws JOSEException {
        if (key instanceof RSAKey rsa) {
            // NIST SP 800-131A: an RSA key of less than 2048 bits signs nothing any more
            return (rsa.size() >= MIN_RSA_KEY_SIZE) ? new RSASSAVerifier(rsa) : null;
        }
        return (key instanceof ECKey ec) ? new ECDSAVerifier(ec) : null;
    }

    /**
     * RFC 9449, section 4.3, check 9, with the normalization of RFC 3986, section 6.2.2
     * and 6.2.3: the query and the fragment are left out, scheme and host are compared
     * whatever their case, and the default port may be named or not.
     */
    private static boolean isSameUri(String htu, String targetUri) {
        if (htu == null) {
            return false;
        }
        try {
            return normalized(new URI(htu)).equals(normalized(new URI(targetUri)));
        }
        catch (URISyntaxException | IllegalArgumentException ex) {
            return false;
        }
    }

    private static String normalized(URI uri) {
        SsfAssert.isTrue(uri.getScheme() != null && uri.getHost() != null, "not a URL");
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        if ((port == 443 && scheme.equals("https")) || (port == 80 && scheme.equals("http"))) {
            port = -1;
        }
        String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty()) ? "/" : uri.getRawPath();
        return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT) + ((port >= 0) ? ":" + port : "") + path;
    }

    /**
     * What a proof is remembered by: its {@code jti} with the key that signed it, as two
     * clients may come to the same {@code jti}. As a hash, which also keeps the store
     * from holding what a client sent as it is.
     */
    private static String proofId(String jti, JWK key) throws JOSEException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : new String[] { key.computeThumbprint().toString(), jti }) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                // with its length, so that no two lists of parts make the same input
                digest.update((bytes.length + ":").getBytes(StandardCharsets.UTF_8));
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

}
