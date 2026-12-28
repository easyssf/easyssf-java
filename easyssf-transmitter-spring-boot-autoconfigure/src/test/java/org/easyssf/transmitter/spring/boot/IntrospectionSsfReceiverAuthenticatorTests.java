package org.easyssf.transmitter.spring.boot;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.transmitter.auth.SsfReceiverAccess;
import org.easyssf.transmitter.auth.SsfReceiverAuthenticator;
import org.easyssf.transmitter.receiver.InMemorySsfReceiverRegistrationStore;
import org.easyssf.transmitter.receiver.SsfReceiverRegistration;
import org.easyssf.transmitter.receiver.SsfReceiverRegistrationStore;
import org.easyssf.transmitter.spring.boot.oauth2.HttpSsfTokenIntrospector;
import org.easyssf.transmitter.spring.boot.oauth2.HttpSsfTokenIntrospector.ClientAuthentication;
import org.easyssf.transmitter.spring.boot.oauth2.IntrospectionSsfReceiverAuthenticator;
import org.junit.jupiter.api.Test;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Receivers that are clients of an authorization server that is asked about every access
 * token (RFC 7662), here with opaque tokens.
 */
class IntrospectionSsfReceiverAuthenticatorTests {

    private static final String TRANSMITTER = "https://transmitter.example";

    private static final String ACME = "https://login.acme.example";

    private static final URI ENDPOINT = URI.create(ACME + "/oauth2/introspect");

    private static final String LONG_SECRET = "a-secret-of-thirty-two-bytes-or-more";

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    private final SsfReceiverRegistrationStore registrations = new InMemorySsfReceiverRegistrationStore();

    /** What the authorization server knows: the answer for each token. */
    private final Map<String, Map<String, Object>> tokens = new LinkedHashMap<>();

    private final List<String> asked = new ArrayList<>();

    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);

    private final IntrospectionSsfReceiverAuthenticator authenticator = new IntrospectionSsfReceiverAuthenticator(ACME,
            Map.of("ssf-client", "acme"), (token) -> {
                this.asked.add(token);
                // RFC 7662, section 2.2: a token that is not known is not active
                return this.tokens.getOrDefault(token, Map.of("active", false));
            });

    IntrospectionSsfReceiverAuthenticatorTests() {
        this.authenticator.setReceiverRegistrations(this.registrations);
        this.authenticator.setClock(new Clock() {
            @Override
            public Instant instant() {
                return IntrospectionSsfReceiverAuthenticatorTests.this.now.get();
            }

            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }
        });
    }

    @Test
    void tokenTheAuthorizationServerDoesNotKnowIsRefused() {
        assertRefused("unknown");
        assertThat(this.asked).containsExactly("unknown");
    }

    @Test
    void tokenThatIsNotActiveIsRefused() {
        issue("revoked", (claims) -> claims.put("active", false));
        assertRefused("revoked");
        // active is a boolean, RFC 7662, section 2.2
        issue("odd", (claims) -> claims.put("active", "true"));
        assertRefused("odd");
        issue("silent", (claims) -> claims.remove("active"));
        assertRefused("silent");
    }

    @Test
    void tokenIsRefusedWhenTheAuthorizationServerDoesNotAnswer() {
        IntrospectionSsfReceiverAuthenticator down = new IntrospectionSsfReceiverAuthenticator(ACME,
                Map.of("ssf-client", "acme"), (token) -> {
                    throw new IllegalStateException("connection refused");
                });
        SsfReceiverAuthenticator.Result result = down.authenticate(TRANSMITTER, "Bearer opaque");
        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.refused()).isTrue();
    }

    @Test
    void expiredAndNotYetValidTokensAreRefusedWhateverActiveSays() {
        issue("expired", (claims) -> claims.put("exp", NOW.getEpochSecond()));
        assertRefused("expired");
        issue("early", (claims) -> claims.put("nbf", NOW.getEpochSecond() + 60));
        assertRefused("early");
        issue("unreadable", (claims) -> claims.put("exp", "tomorrow"));
        assertRefused("unreadable");
    }

    @Test
    void tokenThatIsNotForTheTransmitterIsRefused() {
        issue("other-api", (claims) -> claims.put("aud", "https://api.acme.example"));
        assertRefused("other-api");
        issue("no-audience", (claims) -> claims.remove("aud"));
        assertRefused("no-audience");
        // unless that audience is one the transmitter is known by
        this.authenticator.setAudiences(List.of("https://api.acme.example"));
        assertThat(authenticate("other-api").isAuthenticated()).isTrue();
    }

    @Test
    void tokenOfAClientThatIsNoReceiverIsRefused() {
        issue("another", (claims) -> {
            claims.put("client_id", "another-client");
            claims.put("sub", "another-client");
        });
        assertRefused("another");
        issue("nobody", (claims) -> claims.remove("client_id"));
        assertRefused("nobody");
    }

    @Test
    void tokenAUserGotForTheClientIsRefusedUnlessThatIsAllowed() {
        issue("of-alice", (claims) -> claims.put("sub", "alice"));
        assertRefused("of-alice");
        this.authenticator.setClientCredentialsOnly(false);
        assertThat(authenticate("of-alice").receiver()).isEqualTo("acme");
    }

    @Test
    void responseOfAnotherIssuerIsRefused() {
        issue("elsewhere", (claims) -> claims.put("iss", "https://login.evil.example"));
        assertRefused("elsewhere");
    }

    @Test
    void jwtOfAnotherIssuerIsNotShownToTheAuthorizationServer() throws Exception {
        // RFC 7662, section 4
        assertRefused(jwt("https://login.globex.example"));
        assertThat(this.asked).isEmpty();
        // its own JWT is asked about like every token
        String own = jwt(ACME);
        issue(own, (claims) -> {
        });
        assertThat(authenticate(own).receiver()).isEqualTo("acme");
    }

    @Test
    void tokenBoundToAKeyIsRefusedAsABearerToken() {
        issue("bound", (claims) -> claims.put("cnf", Map.of("jkt", "0ZcOCORZNYy-DWpqq30jZyJGHTN0d2HglBV3uiguA4I")));
        assertRefused("bound");
    }

    @Test
    void opaqueTokenOfAReceiverIsAccepted() {
        issue("opaque", (claims) -> {
        });
        SsfReceiverAuthenticator.Result result = authenticate("opaque");
        assertThat(result.receiver()).isEqualTo("acme");
        assertThat(result.access()).isEqualTo(SsfReceiverAccess.MANAGE);
        // aud as an array, the scope to read, and Keycloak's way to say whose token it is
        this.authenticator.setClientTokenClaims(Map.of("username", "service-account-{client_id:lowercase}"));
        issue("keycloak", (claims) -> {
            claims.put("aud", List.of("account", TRANSMITTER));
            claims.put("scope", "profile ssf.read");
            claims.put("sub", "6f1c0d5e-service-account");
            claims.put("username", "service-account-ssf-client");
            claims.remove("client_id");
            claims.put("azp", "ssf-client");
        });
        this.authenticator.setClientTokenClaims(Map.of("sub", "{client_id}"));
        assertRefused("keycloak");
        this.authenticator.setClientTokenClaims(Map.of("username", "service-account-{client_id:lowercase}"));
        assertThat(authenticate("keycloak").access()).isEqualTo(SsfReceiverAccess.READ);
    }

    @Test
    void everyRequestAsksUnlessAnswersAreKept() {
        issue("opaque", (claims) -> {
        });
        authenticate("opaque");
        authenticate("opaque");
        assertThat(this.asked).hasSize(2);
        // revoked: refused with the next request
        this.tokens.remove("opaque");
        assertRefused("opaque");
    }

    @Test
    void keptAnswerIsUsedForItsTimeAndNotBeyondTheExpiryOfTheToken() {
        this.authenticator.setCacheDuration(Duration.ofSeconds(30));
        issue("opaque", (claims) -> {
        });
        issue("short", (claims) -> claims.put("exp", NOW.getEpochSecond() + 10));
        authenticate("opaque");
        authenticate("short");
        this.tokens.clear();
        this.now.set(NOW.plusSeconds(9));
        assertThat(authenticate("opaque").isAuthenticated()).isTrue();
        assertThat(authenticate("short").isAuthenticated()).isTrue();
        assertThat(this.asked).hasSize(2);
        // the token expired before the answer would have
        this.now.set(NOW.plusSeconds(10));
        assertRefused("short");
        assertThat(authenticate("opaque").isAuthenticated()).isTrue();
        // and a revoked one is asked about again when its answer is not kept any longer
        this.now.set(NOW.plusSeconds(30));
        assertRefused("opaque");
    }

    @Test
    void refusalIsNotKept() {
        this.authenticator.setCacheDuration(Duration.ofSeconds(30));
        assertRefused("opaque");
        issue("opaque", (claims) -> {
        });
        assertThat(authenticate("opaque").isAuthenticated()).isTrue();
    }

    @Test
    void registrationOfTheReceiverLimitsWhatItsTokenAllows() {
        this.registrations.save(TRANSMITTER,
                SsfReceiverRegistration.builder("acme").access(SsfReceiverAccess.READ).build());
        issue("opaque", (claims) -> {
        });
        assertThat(authenticate("opaque").access()).isEqualTo(SsfReceiverAccess.READ);
    }

    @Test
    void faultOfTheIntrospectionEndpointIsNoAnswer() {
        HttpSsfTokenIntrospector unauthorized = HttpSsfTokenIntrospector.builder(ENDPOINT, "transmitter", "wrong")
            .httpClient((request) -> new SsfHttpResponse(401, Map.of(), "{\"active\":true}"))
            .build();
        assertThatIllegalStateException().isThrownBy(() -> unauthorized.introspect("opaque"))
            .withMessageContaining("401")
            .withMessageNotContaining("wrong");
        HttpSsfTokenIntrospector html = HttpSsfTokenIntrospector.builder(ENDPOINT, "transmitter", "secret")
            .httpClient((request) -> new SsfHttpResponse(200, Map.of(), "<html>"))
            .build();
        assertThatIllegalStateException().isThrownBy(() -> html.introspect("opaque"));
    }

    @Test
    void clientAssertionNeedsASecretThatIsLongEnoughAndAnAudience() {
        // RFC 7518, section 3.2
        assertThatIllegalArgumentException()
            .isThrownBy(() -> HttpSsfTokenIntrospector.builder(ENDPOINT, "transmitter", "short")
                .authentication(ClientAuthentication.CLIENT_SECRET_JWT)
                .audience(ACME)
                .build())
            .withMessageNotContaining("short");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> HttpSsfTokenIntrospector.builder(ENDPOINT, "transmitter", LONG_SECRET)
                .authentication(ClientAuthentication.CLIENT_SECRET_JWT)
                .build());
        assertThat(ClientAuthentication.from("private_key_jwt")).isNull();
        assertThat(ClientAuthentication.from("client_secret_post")).isEqualTo(ClientAuthentication.CLIENT_SECRET_POST);
    }

    @Test
    void introspectionEndpointIsCalledAsRfc7662HasIt() {
        List<SsfHttpRequest> requests = new ArrayList<>();
        HttpSsfTokenIntrospector introspector = HttpSsfTokenIntrospector.builder(ENDPOINT, "transmitter", "s3cr&t:")
            .httpClient(answering(requests))
            .build();
        assertThat(introspector.introspect("a+b/c=")).containsEntry("active", true)
            .containsEntry("client_id", "ssf-client");
        SsfHttpRequest request = requests.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.uri()).isEqualTo(ENDPOINT);
        // RFC 7662, section 2.1: the token as a form parameter
        assertThat(request.body()).isEqualTo("token=a%2Bb%2Fc%3D&token_type_hint=access_token");
        assertThat(request.headers()).containsEntry("Content-Type", "application/x-www-form-urlencoded");
        // RFC 6749, section 2.3.1: identifier and secret form-encoded, then Basic
        assertThat(request.headers()).containsEntry("Authorization", "Basic "
                + Base64.getEncoder().encodeToString("transmitter:s3cr%26t%3A".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void clientAuthenticatesWithItsSecretInTheFormWhereThatIsItsWay() {
        List<SsfHttpRequest> requests = new ArrayList<>();
        HttpSsfTokenIntrospector.builder(ENDPOINT, "transmitter", "s3cr&t:")
            .authentication(ClientAuthentication.CLIENT_SECRET_POST)
            .httpClient(answering(requests))
            .build()
            .introspect("opaque");
        SsfHttpRequest request = requests.getFirst();
        assertThat(request.body())
            .isEqualTo("token=opaque&token_type_hint=access_token&client_id=transmitter&client_secret=s3cr%26t%3A");
        assertThat(request.headers()).doesNotContainKey("Authorization");
    }

    @Test
    void clientAuthenticatesWithAnAssertionSignedWithItsSecretWhereThatIsItsWay() throws Exception {
        List<SsfHttpRequest> requests = new ArrayList<>();
        HttpSsfTokenIntrospector introspector = HttpSsfTokenIntrospector.builder(ENDPOINT, "transmitter", LONG_SECRET)
            .authentication(ClientAuthentication.CLIENT_SECRET_JWT)
            .audience(ACME)
            .clock(Clock.fixed(NOW, ZoneOffset.UTC))
            .httpClient(answering(requests))
            .build();
        introspector.introspect("opaque");
        introspector.introspect("opaque");
        SsfHttpRequest request = requests.getFirst();
        assertThat(request.headers()).doesNotContainKey("Authorization");
        // the secret signs and is not sent
        assertThat(request.body()).doesNotContain(LONG_SECRET).doesNotContain("client_secret=");
        Map<String, String> form = form(request);
        assertThat(form).containsEntry("token", "opaque")
            .containsEntry("client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer");
        SignedJWT assertion = SignedJWT.parse(form.get("client_assertion"));
        assertThat(assertion.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.HS256);
        assertThat(assertion.verify(new MACVerifier(LONG_SECRET.getBytes(StandardCharsets.UTF_8)))).isTrue();
        // RFC 7523, section 3
        JWTClaimsSet claims = assertion.getJWTClaimsSet();
        assertThat(claims.getIssuer()).isEqualTo("transmitter");
        assertThat(claims.getSubject()).isEqualTo("transmitter");
        assertThat(claims.getAudience()).containsExactly(ACME);
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(NOW.plusSeconds(60));
        // for one use
        assertThat(claims.getJWTID()).isNotBlank()
            .isNotEqualTo(SignedJWT.parse(form(requests.get(1)).get("client_assertion")).getJWTClaimsSet().getJWTID());
    }

    private static SsfHttpClient answering(List<SsfHttpRequest> requests) {
        return (request) -> {
            requests.add(request);
            return new SsfHttpResponse(200, Map.of(), "{\"active\":true,\"client_id\":\"ssf-client\"}");
        };
    }

    private static Map<String, String> form(SsfHttpRequest request) {
        Map<String, String> form = new LinkedHashMap<>();
        for (String pair : request.body().split("&")) {
            int equals = pair.indexOf('=');
            form.put(pair.substring(0, equals), URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
        }
        return form;
    }

    private void assertRefused(String token) {
        SsfReceiverAuthenticator.Result result = authenticate(token);
        assertThat(result.isAuthenticated()).isFalse();
        assertThat(result.refused()).isTrue();
    }

    private SsfReceiverAuthenticator.Result authenticate(String token) {
        return this.authenticator.authenticate(TRANSMITTER, "Bearer " + token);
    }

    /**
     * The answer for an access token of a client that got it for itself, for the
     * transmitter and with the scope to manage streams, changed by the test.
     */
    private void issue(String token, Consumer<Map<String, Object>> change) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("active", true);
        claims.put("client_id", "ssf-client");
        claims.put("sub", "ssf-client");
        claims.put("aud", TRANSMITTER);
        claims.put("scope", "ssf.manage");
        claims.put("exp", NOW.getEpochSecond() + 300);
        change.accept(claims);
        this.tokens.put(token, claims);
    }

    private static String jwt(String issuer) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
                new JWTClaimsSet.Builder().issuer(issuer).build());
        jwt.sign(new MACSigner(new byte[32]));
        return jwt.serialize();
    }

}
