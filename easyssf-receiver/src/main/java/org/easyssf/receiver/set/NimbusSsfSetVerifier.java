package org.easyssf.receiver.set;

import java.net.URI;
import java.security.Key;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.easyssf.core.SsfDeliveryProtocol;
import org.easyssf.core.event.SsfEventToken;
import org.easyssf.core.event.SubjectCompatibilityMode;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpException;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUnicode;
import org.easyssf.receiver.transmitter.SsfTransmitterUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.jwk.source.RateLimitReachedException;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.BadJWSException;
import com.nimbusds.jose.proc.JWSKeySelector;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.Resource;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

/**
 * {@link SsfSetVerifier} that verifies SET signatures against the transmitter's JWK Set
 * and validates the claims required by RFC 8417 and the SSF profile.
 *
 * <p>
 * The JWK Set location is resolved on first use, so a transmitter that is not reachable
 * does not prevent the receiver from starting. The JWK Set is cached and fetched again
 * when a SET is signed with a key that is not in it.
 */
public class NimbusSsfSetVerifier implements SsfSetVerifier {

    /**
     * The media type a SET must be explicitly typed with (RFC 8417, section 2.3).
     */
    public static final String SECEVENT_JWT_TYPE = SsfDeliveryProtocol.SET_JWT_TYPE;

    /**
     * The JWS algorithms a SET may be signed with unless {@link #setAcceptedAlgorithms
     * others} are set: RSA with PKCS #1 v1.5 or PSS padding and ECDSA on the curves P-384
     * and P-521. Neither SSF 1.0 nor the CAEP Interoperability Profile prescribes an
     * algorithm; the profile required {@code RS256} in earlier drafts. Algorithms on
     * 256-bit elliptic curves ({@code ES256}, {@code ES256K}, {@code EdDSA},
     * {@code Ed25519}) are left out, as draft-jones-jose-update-alg-recommendations
     * deprecates them.
     */
    public static final List<String> DEFAULT_ACCEPTED_ALGORITHMS = List.of("RS256", "RS384", "RS512", "PS256", "PS384",
            "PS512", "ES384", "ES512");

    /**
     * The longest {@code jti} a SET may have, in characters. RFC 7519 sets no limit, but
     * the {@code jti} is what the receiver remembers a SET by, and the JDBC stores keep
     * it in a column of this length: a SET with a longer one could neither be recorded as
     * processed nor be acknowledged, and would be delivered again for good. For the same
     * reason a {@code jti} may not hold U+0000, which PostgreSQL does not keep.
     */
    public static final int MAX_JTI_LENGTH = 255;

    // draft-jones-jose-update-alg-recommendations-00, section 3: deprecated; EdDSA
    // (RFC 8037) covers Ed25519 as well
    private static final Set<JWSAlgorithm> ALGORITHMS_ON_256_BIT_CURVES = Set.of(JWSAlgorithm.ES256,
            JWSAlgorithm.ES256K, JWSAlgorithm.EdDSA, JWSAlgorithm.Ed25519);

    private static final Logger logger = LoggerFactory.getLogger(NimbusSsfSetVerifier.class);

    private final String issuer;

    private final Supplier<String> jwkSetUri;

    private final SsfHttpClient httpClient;

    private Supplier<? extends Collection<String>> expectedAudiences = List::of;

    private Set<JWSAlgorithm> acceptedAlgorithms = parse(DEFAULT_ACCEPTED_ALGORITHMS);

    private int minRsaKeySize = 2048;

    private boolean requireTypeHeader = true;

    private SubjectCompatibilityMode subjectCompatibility = SubjectCompatibilityMode.STRICT_SSF_1_0;

    private Duration clockSkew = Duration.ofSeconds(60);

    /** what is asked about a SET that is verified */
    private final List<SsfSetPolicy> policies = new CopyOnWriteArrayList<>();

    private Clock clock = Clock.systemUTC();

    private volatile ConfigurableJWTProcessor<SecurityContext> processor;

    private final ReentrantLock lock = new ReentrantLock();

    /**
     * Whether the last attempt to retrieve the JWK Set failed. Tells a fetch the rate
     * limit refused during an outage from one it refused because the JWK Set was fetched
     * a moment ago and does not contain the key.
     */
    private volatile boolean keysUnavailable;

    /**
     * @param issuer the issuer every SET must be issued by
     * @param jwkSetUri supplies the location of the transmitter's JWK Set, may throw
     * {@link SsfTransmitterUnavailableException}
     * @param httpClient used to fetch the JWK Set
     */
    public NimbusSsfSetVerifier(String issuer, Supplier<String> jwkSetUri, SsfHttpClient httpClient) {
        SsfAssert.hasText(issuer, "issuer must not be empty");
        SsfAssert.notNull(jwkSetUri, "jwkSetUri must not be null");
        SsfAssert.notNull(httpClient, "httpClient must not be null");
        this.issuer = issuer;
        this.jwkSetUri = jwkSetUri;
        this.httpClient = httpClient;
    }

    /**
     * Sets the audience every SET must be addressed to, {@code null} to accept any.
     */
    public void setExpectedAudience(String expectedAudience) {
        List<String> audiences = (expectedAudience != null) ? List.of(expectedAudience) : List.of();
        this.expectedAudiences = () -> audiences;
    }

    /**
     * Sets a supplier of the audiences a SET must be addressed to, consulted for every
     * SET. A SET has to be addressed to at least one of them, any audience is accepted
     * while the supplier returns none.
     */
    public void setExpectedAudiences(Supplier<? extends Collection<String>> expectedAudiences) {
        SsfAssert.notNull(expectedAudiences, "expectedAudiences must not be null");
        this.expectedAudiences = expectedAudiences;
    }

    /**
     * Sets the JWS algorithms SETs may be signed with,
     * {@link #DEFAULT_ACCEPTED_ALGORITHMS} by default. Only asymmetric signature
     * algorithms are allowed. An algorithm on a 256-bit elliptic curve ({@code ES256},
     * {@code ES256K}, {@code EdDSA}, {@code Ed25519}) is accepted when asked for, with a
     * warning. Has to be called before the first SET is verified.
     * @throws IllegalArgumentException if an algorithm is unknown or not a signature
     * algorithm with a public key
     */
    public void setAcceptedAlgorithms(Collection<String> acceptedAlgorithms) {
        SsfAssert.notEmpty(acceptedAlgorithms, "acceptedAlgorithms must not be empty");
        Set<JWSAlgorithm> algorithms = parse(acceptedAlgorithms);
        List<String> deprecated = algorithms.stream()
            .filter(ALGORITHMS_ON_256_BIT_CURVES::contains)
            .map(JWSAlgorithm::getName)
            .sorted()
            .toList();
        if (!deprecated.isEmpty()) {
            logger.warn("SETs of " + this.issuer + " may be signed with " + String.join(", ", deprecated)
                    + ": algorithms on 256-bit elliptic curves are being deprecated for JOSE, "
                    + "ask the transmitter for RSA with 3072 bits or more, ES384 or ES512");
        }
        this.acceptedAlgorithms = algorithms;
    }

    private static Set<JWSAlgorithm> parse(Collection<String> acceptedAlgorithms) {
        Set<JWSAlgorithm> algorithms = new HashSet<>();
        for (String name : acceptedAlgorithms) {
            JWSAlgorithm algorithm = JWSAlgorithm.parse(name.trim());
            SsfAssert.isTrue(JWSAlgorithm.Family.SIGNATURE.contains(algorithm),
                    "Not an asymmetric signature algorithm: " + name);
            algorithms.add(algorithm);
        }
        return Set.copyOf(algorithms);
    }

    /**
     * Sets the minimum size of RSA signing keys in bits, 2048 by default, {@code 0} to
     * accept any. Neither SSF 1.0 nor the CAEP Interoperability Profile prescribes a
     * size; set 3072 where the transmitter signs with such a key.
     */
    public void setMinRsaKeySize(int minRsaKeySize) {
        this.minRsaKeySize = minRsaKeySize;
    }

    /**
     * Whether a SET must have a {@code typ} header of {@value #SECEVENT_JWT_TYPE}.
     */
    public void setRequireTypeHeader(boolean requireTypeHeader) {
        this.requireTypeHeader = requireTypeHeader;
    }

    /**
     * How strictly the subject of a SET is validated:
     * {@link SubjectCompatibilityMode#STRICT_SSF_1_0} requires the top-level
     * {@code sub_id} claim of SSF 1.0, {@link SubjectCompatibilityMode#LEGACY} accepts
     * SETs of transmitters following earlier drafts, which put the subject into the event
     * payload.
     */
    public void setSubjectCompatibilityMode(SubjectCompatibilityMode subjectCompatibility) {
        SsfAssert.notNull(subjectCompatibility, "subjectCompatibility must not be null");
        this.subjectCompatibility = subjectCompatibility;
    }

    /**
     * Sets how far in the future a SET may be issued according to the local clock.
     */
    public void setClockSkew(Duration clockSkew) {
        SsfAssert.notNull(clockSkew, "clockSkew must not be null");
        this.clockSkew = clockSkew;
    }

    /**
     * Adds a policy that is asked about every SET once its signature and claims are
     * verified, after the ones added before: {@link SsfSetMaxAgePolicy} for the age of a
     * SET by its events, or one of the application. A SET a policy refuses is not
     * returned.
     */
    public void addPolicy(SsfSetPolicy policy) {
        SsfAssert.notNull(policy, "policy must not be null");
        this.policies.add(policy);
    }

    /**
     * Takes a policy away again that was added: for whoever asks it elsewhere from now
     * on, around a verifier that passes on to this one for instance.
     * @return whether the policy was among the ones of this verifier
     */
    public boolean removePolicy(SsfSetPolicy policy) {
        return this.policies.remove(policy);
    }

    /**
     * @return the policies that are asked about a SET, in their order
     */
    public List<SsfSetPolicy> getPolicies() {
        return List.copyOf(this.policies);
    }

    public void setClock(Clock clock) {
        SsfAssert.notNull(clock, "clock must not be null");
        this.clock = clock;
    }

    @Override
    public boolean knowsIssuer(String issuer) {
        return this.issuer.equals(issuer);
    }

    @Override
    public SsfEventToken verify(String encodedSet) {
        ConfigurableJWTProcessor<SecurityContext> processor = getProcessor();
        SignedJWT jwt;
        try {
            jwt = SignedJWT.parse(encodedSet);
        }
        catch (ParseException ex) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST, "The SET is not a signed JWT", ex);
        }
        JWTClaimsSet claims;
        try {
            claims = processor.process(jwt, null);
        }
        catch (BadJWSException ex) {
            throw invalid(SsfSetVerificationException.INVALID_KEY, "The signature of the SET is invalid", ex);
        }
        catch (BadJOSEException ex) {
            // Nimbus reports a key that is unknown, too small or of another algorithm
            // this way
            boolean noAcceptableKey = String.valueOf(ex.getMessage()).contains("no matching key");
            throw invalid(
                    noAcceptableKey ? SsfSetVerificationException.INVALID_KEY
                            : SsfSetVerificationException.INVALID_REQUEST,
                    "The SET was rejected: " + ex.getMessage(), ex);
        }
        catch (RateLimitReachedException ex) {
            if (this.keysUnavailable) {
                // the JWK Set could not be retrieved a moment ago and Nimbus does not
                // try again that soon: the SET is as little to blame as the one before
                throw new SsfTransmitterUnavailableException("Could not retrieve the keys to verify the SET", ex);
            }
            // the JWK Set was fetched a moment ago and does not contain the key
            throw invalid(SsfSetVerificationException.INVALID_KEY, "The SET is signed with an unknown key", ex);
        }
        catch (KeySourceException ex) {
            // neither malformed nor invalid: the transmitter's keys could not be
            // retrieved
            this.keysUnavailable = true;
            throw new SsfTransmitterUnavailableException("Could not retrieve the keys to verify the SET", ex);
        }
        catch (JOSEException ex) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST, "The SET was rejected: " + ex.getMessage(), ex);
        }
        validate(jwt, claims);
        SsfEventToken eventToken = toEventToken(claims);
        // a SET of the transmitter, whatever comes now: what the receiver demands of it
        for (SsfSetPolicy policy : this.policies) {
            policy.check(eventToken);
        }
        return eventToken;
    }

    /**
     * RFC 8259, section 8.2: a JSON string may hold an escaped surrogate without its
     * pair, which is not Unicode and which the parser passes on. An identifier with one,
     * a {@code jti} for instance, cannot be written as UTF-8, so the SET could neither be
     * remembered in a database nor be acknowledged as the one it is; in any other claim
     * it would reach the handlers and what they write to.
     */
    private static boolean isUnicode(Object json) {
        if (json instanceof CharSequence text) {
            return SsfUnicode.isWellFormed(text);
        }
        if (json instanceof Map<?, ?> object) {
            return object.entrySet()
                .stream()
                .allMatch((member) -> isUnicode(member.getKey()) && isUnicode(member.getValue()));
        }
        if (json instanceof Iterable<?> array) {
            for (Object element : array) {
                if (!isUnicode(element)) {
                    return false;
                }
            }
        }
        return true;
    }

    private void validate(SignedJWT jwt, JWTClaimsSet claims) {
        if (!isUnicode(jwt.getHeader().toJSONObject()) || !isUnicode(claims.toJSONObject())) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST,
                    "The SET holds text that is not Unicode, a surrogate without its pair (RFC 8259, section 8.2)",
                    null);
        }
        JOSEObjectType type = jwt.getHeader().getType();
        if (this.requireTypeHeader && (type == null || !SECEVENT_JWT_TYPE.equalsIgnoreCase(type.getType()))) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST,
                    "The SET must be typed with a typ header of " + SECEVENT_JWT_TYPE, null);
        }
        if (!this.issuer.equals(claims.getIssuer())) {
            throw invalid(SsfSetVerificationException.INVALID_ISSUER,
                    "The SET was not issued by the expected transmitter", null);
        }
        Collection<String> expectedAudiences = this.expectedAudiences.get();
        if (!expectedAudiences.isEmpty() && Collections.disjoint(claims.getAudience(), expectedAudiences)) {
            throw invalid(SsfSetVerificationException.INVALID_AUDIENCE, "The SET is not addressed to this receiver",
                    null);
        }
        if (claims.getJWTID() == null || claims.getJWTID().isBlank()) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST, "The SET has no jti claim", null);
        }
        if (claims.getJWTID().length() > MAX_JTI_LENGTH) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST,
                    "The jti claim of the SET is longer than " + MAX_JTI_LENGTH + " characters", null);
        }
        if (claims.getJWTID().indexOf('\0') >= 0) {
            // Unicode, and JSON can write it (RFC 8259, section 7), but PostgreSQL does
            // not take it in a text column: the SET could not be recorded as processed
            throw invalid(SsfSetVerificationException.INVALID_REQUEST,
                    "The jti claim of the SET holds the character U+0000", null);
        }
        Date issuedAt = claims.getIssueTime();
        if (issuedAt == null) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST, "The SET has no iat claim", null);
        }
        if (issuedAt.toInstant().isAfter(this.clock.instant().plus(this.clockSkew))) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST, "The SET was issued in the future", null);
        }
        if (!(claims.getClaim("events") instanceof Map<?, ?> events) || events.isEmpty()) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST, "The SET has no events claim", null);
        }
        // RFC 8417, section 2.2: the name of an event is a URI. One without a name is
        // refused here, rather than failing in every handler and coming back forever
        if (events.keySet().stream().anyMatch((eventType) -> !(eventType instanceof String name) || name.isBlank())) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST, "The SET has an event without an event type",
                    null);
        }
        if (this.subjectCompatibility == SubjectCompatibilityMode.STRICT_SSF_1_0
                && !(claims.getClaim("sub_id") instanceof Map<?, ?> subjectId && !subjectId.isEmpty())) {
            throw invalid(SsfSetVerificationException.INVALID_REQUEST,
                    "The SET has no top-level sub_id claim, which SSF 1.0 requires (the subject compatibility mode"
                            + " LEGACY accepts SETs of transmitters that put the subject into the event)",
                    null);
        }
    }

    private static SsfSetVerificationException invalid(String errorCode, String message, Throwable cause) {
        return new SsfSetVerificationException(errorCode, message, cause);
    }

    private static SsfEventToken toEventToken(JWTClaimsSet claims) {
        // the claims were checked above; the token is what they say
        return SsfEventToken.parse(claims.toJSONObject());
    }

    private ConfigurableJWTProcessor<SecurityContext> getProcessor() {
        ConfigurableJWTProcessor<SecurityContext> processor = this.processor;
        if (processor != null) {
            return processor;
        }
        // a lock, not a monitor: resolving the JWK Set location may call the
        // transmitter, and a virtual thread waiting for it must not pin its carrier
        // (Java 21 to 23)
        this.lock.lock();
        try {
            processor = this.processor;
            if (processor == null) {
                processor = createProcessor();
                this.processor = processor;
            }
        }
        finally {
            this.lock.unlock();
        }
        return processor;
    }

    private ConfigurableJWTProcessor<SecurityContext> createProcessor() {
        URI jwkSetUri = URI.create(this.jwkSetUri.get());
        JWKSource<SecurityContext> jwkSource;
        try {
            jwkSource = JWKSourceBuilder.<SecurityContext>create(jwkSetUri.toURL(), (url) -> fetchJwkSet(jwkSetUri))
                .refreshAheadCache(false)
                .build();
        }
        catch (java.net.MalformedURLException ex) {
            throw new IllegalStateException("The JWK Set location is no URL", ex);
        }
        JWSKeySelector<SecurityContext> keySelector = new JWSVerificationKeySelector<>(this.acceptedAlgorithms,
                jwkSource);
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector((header, context) -> keySelector.selectJWSKeys(header, context)
            .stream()
            .filter(this::hasAcceptableSize)
            .filter((key) -> isOfTheCurveOf(header.getAlgorithm(), key))
            .toList());
        // typ header and claims are validated by this class
        processor.setJWSTypeVerifier((type, context) -> {
        });
        processor.setJWTClaimsSetVerifier((claims, context) -> {
        });
        return processor;
    }

    private Resource fetchJwkSet(URI jwkSetUri) throws java.io.IOException {
        // whether the keys can be had is known here and nowhere else: a SET that is
        // verified with a key that was kept says nothing about it
        SsfHttpResponse response;
        try {
            response = this.httpClient.send(SsfHttpRequest.get(jwkSetUri));
        }
        catch (java.io.IOException ex) {
            this.keysUnavailable = true;
            throw ex;
        }
        if (!response.isSuccessful()) {
            this.keysUnavailable = true;
            throw new SsfHttpException("The JWK Set endpoint answered with status " + response.status());
        }
        this.keysUnavailable = false;
        return new Resource(response.body(), response.header("Content-Type"));
    }

    /**
     * RFC 7518, section 3.4: an ECDSA algorithm goes with one curve, ES384 with P-384 and
     * ES512 with P-521. A key of another curve is no key for the SET, which is what its
     * transmitter is told ({@code invalid_key}, RFC 8935, section 2.4), where Nimbus
     * would fail on it as on a SET that cannot be read.
     */
    private static boolean isOfTheCurveOf(JWSAlgorithm algorithm, Key key) {
        if (!(key instanceof ECPublicKey ecKey) || !JWSAlgorithm.Family.EC.contains(algorithm)) {
            return true;
        }
        int fieldSize = ecKey.getParams().getCurve().getField().getFieldSize();
        if (JWSAlgorithm.ES384.equals(algorithm)) {
            return fieldSize == 384;
        }
        if (JWSAlgorithm.ES512.equals(algorithm)) {
            return fieldSize == 521;
        }
        // ES256 and ES256K
        return fieldSize == 256;
    }

    private boolean hasAcceptableSize(Key key) {
        return !(key instanceof RSAPublicKey rsaKey) || rsaKey.getModulus().bitLength() >= this.minRsaKeySize;
    }

}
