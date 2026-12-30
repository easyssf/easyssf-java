package org.easyssf.transmitter.auth.oauth2;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

import org.easyssf.core.http.JdkSsfHttpClient;
import org.easyssf.core.http.SsfHttpClient;
import org.easyssf.core.http.SsfHttpRequest;
import org.easyssf.core.http.SsfHttpResponse;
import org.easyssf.core.support.SsfAssert;
import org.easyssf.core.support.SsfUris;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

/**
 * Asks the introspection endpoint of an authorization server (RFC 7662, section 2.1): a
 * {@code POST} of the token as a form, with the transmitter authenticated as a client of
 * that authorization server by its identifier and secret, in one of the ways of
 * {@link ClientAuthentication}. The token leaves the application with every call, and
 * with most of these ways the secret does too, so the endpoint has to be one with TLS.
 */
public final class HttpSsfTokenIntrospector implements SsfTokenIntrospector {

    /** RFC 7523, section 2.2 */
    private static final String JWT_BEARER = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";

    /** RFC 7518, section 3.2: a key for HS256 has 256 bits or more */
    private static final int MIN_SECRET_LENGTH_FOR_JWT = 32;

    private final URI uri;

    private final String clientId;

    private final String clientSecret;

    private final ClientAuthentication authentication;

    private final String audience;

    private final SsfHttpClient httpClient;

    private final Clock clock;

    private HttpSsfTokenIntrospector(Builder builder) {
        this.uri = builder.uri;
        this.clientId = builder.clientId;
        this.clientSecret = builder.clientSecret;
        this.authentication = builder.authentication;
        this.audience = builder.audience;
        this.httpClient = builder.httpClient;
        this.clock = builder.clock;
    }

    /**
     * @param uri the introspection endpoint
     * @param clientId the client the transmitter is at the authorization server
     * @param clientSecret its secret
     */
    public static Builder builder(URI uri, String clientId, String clientSecret) {
        return new Builder(uri, clientId, clientSecret);
    }

    @Override
    public Map<String, Object> introspect(String token) {
        StringBuilder form = new StringBuilder("token=").append(encode(token)).append("&token_type_hint=access_token");
        SsfHttpRequest request = SsfHttpRequest.of("POST", this.uri).withHeader("Accept", "application/json");
        switch (this.authentication) {
            case CLIENT_SECRET_BASIC ->
                // RFC 6749, section 2.3.1: both are form-encoded before they are joined
                request = request.withHeader("Authorization",
                        "Basic " + Base64.getEncoder()
                            .encodeToString((encode(this.clientId) + ":" + encode(this.clientSecret))
                                .getBytes(StandardCharsets.UTF_8)));
            case CLIENT_SECRET_POST -> form.append("&client_id=")
                .append(encode(this.clientId))
                .append("&client_secret=")
                .append(encode(this.clientSecret));
            case CLIENT_SECRET_JWT -> form.append("&client_assertion_type=")
                .append(encode(JWT_BEARER))
                .append("&client_assertion=")
                .append(encode(assertion()));
        }
        try {
            SsfHttpResponse response = this.httpClient
                .execute(request.withBody("application/x-www-form-urlencoded", form.toString()));
            // RFC 7662, section 2.2: a token that is not known is answered with 200 as
            // well; everything else is a fault of the call, section 2.3
            if (response.status() != 200) {
                throw new IllegalStateException("The introspection endpoint " + SsfUris.forMessage(this.uri)
                        + " answered with status " + response.status());
            }
            return JSONObjectUtils.parse(response.body());
        }
        catch (IOException ex) {
            throw new IllegalStateException("The introspection endpoint " + SsfUris.forMessage(this.uri)
                    + " did not answer: " + SsfUris.withoutSecretsOf(ex.getMessage(), this.uri), ex);
        }
        catch (ParseException ex) {
            throw new IllegalStateException(
                    "The introspection endpoint " + SsfUris.forMessage(this.uri) + " did not answer with JSON", ex);
        }
    }

    /**
     * RFC 7523, section 3: the client as issuer and subject, the authorization server as
     * audience, good for a minute and for one use ({@code jti}); signed with the secret
     * (OpenID Connect Core 1.0, section 9, {@code client_secret_jwt}).
     */
    private String assertion() {
        Instant now = this.clock.instant();
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(this.clientId)
            .subject(this.clientId)
            .audience(this.audience)
            .jwtID(UUID.randomUUID().toString())
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(60)))
            .build();
        SignedJWT assertion = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        try {
            assertion.sign(new MACSigner(this.clientSecret.getBytes(StandardCharsets.UTF_8)));
        }
        catch (JOSEException ex) {
            throw new IllegalStateException(
                    "The client assertion for " + SsfUris.forMessage(this.uri) + " could not be signed", ex);
        }
        return assertion.serialize();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /**
     * How the transmitter authenticates at the introspection endpoint, as a client that
     * has a secret (OpenID Connect Core 1.0, section 9).
     */
    public enum ClientAuthentication {

        /**
         * Identifier and secret in the {@code Authorization} header (RFC 6749, section
         * 2.3.1).
         */
        CLIENT_SECRET_BASIC,

        /**
         * Identifier and secret in the form, next to the token.
         */
        CLIENT_SECRET_POST,

        /**
         * A JWT the client signs with its secret (RFC 7523, section 2.2), so that the
         * secret itself is not sent.
         */
        CLIENT_SECRET_JWT;

        /**
         * @param value the name of the method as an authorization server and a client
         * registration have it, {@code client_secret_post}
         * @return the method, {@code null} for one that is not known here
         */
        public static ClientAuthentication from(String value) {
            for (ClientAuthentication candidate : values()) {
                if (candidate.name().equalsIgnoreCase(value)) {
                    return candidate;
                }
            }
            return null;
        }

    }

    /**
     * Builds a {@link HttpSsfTokenIntrospector}.
     */
    public static final class Builder {

        private final URI uri;

        private final String clientId;

        private final String clientSecret;

        private ClientAuthentication authentication = ClientAuthentication.CLIENT_SECRET_BASIC;

        private String audience;

        private SsfHttpClient httpClient;

        private Clock clock = Clock.systemUTC();

        private Builder(URI uri, String clientId, String clientSecret) {
            SsfAssert.notNull(uri, "uri must not be null");
            SsfAssert.hasText(clientId, "clientId must not be empty");
            SsfAssert.hasText(clientSecret, "clientSecret must not be empty");
            this.uri = uri;
            this.clientId = clientId;
            this.clientSecret = clientSecret;
        }

        /**
         * How the transmitter authenticates,
         * {@link ClientAuthentication#CLIENT_SECRET_BASIC} by default.
         */
        public Builder authentication(ClientAuthentication authentication) {
            SsfAssert.notNull(authentication, "authentication must not be null");
            this.authentication = authentication;
            return this;
        }

        /**
         * Who a client assertion is for: the authorization server, which RFC 7523,
         * section 3 leaves open how to name. Its issuer is what newer authorization
         * servers expect, the URL of its token endpoint or of this endpoint what older
         * ones do. Needed for {@link ClientAuthentication#CLIENT_SECRET_JWT} only.
         */
        public Builder audience(String audience) {
            this.audience = audience;
            return this;
        }

        /**
         * What sends the request, a {@link JdkSsfHttpClient} by default.
         */
        public Builder httpClient(SsfHttpClient httpClient) {
            SsfAssert.notNull(httpClient, "httpClient must not be null");
            this.httpClient = httpClient;
            return this;
        }

        /**
         * The clock a client assertion is dated by, the system clock by default.
         */
        public Builder clock(Clock clock) {
            SsfAssert.notNull(clock, "clock must not be null");
            this.clock = clock;
            return this;
        }

        public HttpSsfTokenIntrospector build() {
            if (this.authentication == ClientAuthentication.CLIENT_SECRET_JWT) {
                SsfAssert.hasText(this.audience, "audience must not be empty for client_secret_jwt");
                SsfAssert.isTrue(this.clientSecret.getBytes(StandardCharsets.UTF_8).length >= MIN_SECRET_LENGTH_FOR_JWT,
                        "the client secret must have 32 bytes or more for client_secret_jwt");
            }
            if (this.httpClient == null) {
                this.httpClient = new JdkSsfHttpClient();
            }
            return new HttpSsfTokenIntrospector(this);
        }

    }

}
