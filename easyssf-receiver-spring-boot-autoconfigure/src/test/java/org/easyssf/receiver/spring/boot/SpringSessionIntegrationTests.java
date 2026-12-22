package org.easyssf.receiver.spring.boot;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.easyssf.receiver.session.SsfSessionTerminator;
import org.easyssf.receiver.spring.boot.oidcclient.SpringSessionSsfSessionTerminator;
import org.easyssf.test.TestTransmitter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.complex;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.email;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.issSub;
import static org.easyssf.core.subject.SsfSubjectIdentifiers.opaque;

/**
 * An application that logs users in with OpenID Connect and keeps their sessions with
 * Spring Session in the database, as one with several instances does: the sessions an
 * event ends are found in the store, not in the servlet container.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        // Spring Session is switched off for the other tests of the module; here its JDBC
        // store is on
        "spring.autoconfigure.exclude=" + SpringSessionIntegrationTests.REDIS_AUTO_CONFIGURATIONS,
        "spring.session.jdbc.initialize-schema=always",
        "spring.datasource.url=jdbc:h2:mem:spring-session;DB_CLOSE_DELAY=-1",
        "spring.security.oauth2.client.registration.idp.client-id=test-client",
        "spring.security.oauth2.client.registration.idp.client-secret=secret",
        "spring.security.oauth2.client.registration.idp.authorization-grant-type=authorization_code",
        "spring.security.oauth2.client.registration.idp.redirect-uri={baseUrl}/login/oauth2/code/{registrationId}",
        "spring.security.oauth2.client.registration.idp.scope=openid",
        "spring.security.oauth2.client.provider.idp.authorization-uri=http://127.0.0.1:1/auth",
        "spring.security.oauth2.client.provider.idp.token-uri=http://127.0.0.1:1/token",
        "spring.security.oauth2.client.provider.idp.jwk-set-uri=http://127.0.0.1:1/jwks",
        "spring.security.oauth2.client.provider.idp.user-name-attribute=sub" })
class SpringSessionIntegrationTests {

    /**
     * The auto-configurations of Redis and of the Redis store of Spring Session, which
     * are on the test classpath for the tests with Redis.
     */
    static final String REDIS_AUTO_CONFIGURATIONS = "org.springframework.boot.session.data.redis.autoconfigure.SessionDataRedisAutoConfiguration,"
            + "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration,"
            + "org.springframework.boot.data.redis.autoconfigure.DataRedisReactiveAutoConfiguration,"
            + "org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration";

    private static final TestTransmitter transmitter = new TestTransmitter();

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private SsfSessionTerminator sessionTerminator;

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void transmitterProperties(DynamicPropertyRegistry registry) {
        registry.add("easyssf.receiver.transmitter-issuer", transmitter::issuer);
        registry.add("easyssf.receiver.expected-audience", () -> TestTransmitter.AUDIENCE);
    }

    @AfterAll
    static void stopTransmitter() {
        transmitter.close();
    }

    @Test
    void sessionsAreKeptInTheStoreAndTerminatedThere() throws Exception {
        assertThat(this.sessionTerminator).isInstanceOf(SpringSessionSsfSessionTerminator.class);
        String session = login("alice", "sid-1", transmitter.issuer());
        assertThat(get("/me", session).body()).isEqualTo("alice");
        assertThat(storedSessions("alice")).isEqualTo(1);

        assertThat(push(transmitter.set("CaepSessionRevoked", issSub(transmitter.issuer(), "alice"))).statusCode())
            .isEqualTo(202);

        assertThat(storedSessions("alice")).isZero();
        assertThat(get("/me", session).statusCode()).isEqualTo(302);
    }

    @Test
    void sessionRevokedEventEndsThatSessionOfTheUserOnly() throws Exception {
        String revoked = login("bob", "sid-2", transmitter.issuer());
        String otherSession = login("bob", "sid-3", transmitter.issuer());
        String otherUser = login("carol", "sid-2", transmitter.issuer());

        assertThat(push(
                transmitter.set("CaepSessionRevoked", complex(issSub(transmitter.issuer(), "bob"), opaque("sid-2"))))
            .statusCode()).isEqualTo(202);

        assertThat(get("/me", revoked).statusCode()).isEqualTo(302);
        assertThat(get("/me", otherSession).body()).isEqualTo("bob");
        assertThat(get("/me", otherUser).body()).isEqualTo("carol");
    }

    @Test
    void userOfAnotherIssuerAndSubjectWithoutPrincipalNameKeepTheirSessions() throws Exception {
        String elsewhere = login("dave", "sid-4", "https://other.example");
        String here = login("erin", "sid-5", transmitter.issuer());

        assertThat(push(transmitter.set("CaepSessionRevoked", issSub(transmitter.issuer(), "dave"))).statusCode())
            .isEqualTo(202);
        assertThat(push(transmitter.set("CaepSessionRevoked", opaque("dave"))).statusCode()).isEqualTo(202);
        // the store has no index for an email address or a session identifier
        assertThat(push(transmitter.set("CaepSessionRevoked", email("erin@example.com"))).statusCode()).isEqualTo(202);
        assertThat(push(transmitter.set("CaepSessionRevoked", opaque("sid-5"))).statusCode()).isEqualTo(202);

        assertThat(get("/me", elsewhere).body()).isEqualTo("dave");
        assertThat(get("/me", here).body()).isEqualTo("erin");
    }

    private int storedSessions(String principalName) {
        Integer count = this.jdbc.queryForObject("SELECT COUNT(*) FROM SPRING_SESSION WHERE PRINCIPAL_NAME = ?",
                Integer.class, principalName);
        return (count != null) ? count : -1;
    }

    private String login(String subject, String sessionId, String issuer) throws Exception {
        String query = "sub=" + subject + "&sid=" + sessionId + "&iss="
                + URLEncoder.encode(issuer, StandardCharsets.UTF_8);
        HttpResponse<String> response = get("/test-login?" + query, null);
        assertThat(response.statusCode()).isEqualTo(200);
        String cookie = response.headers().firstValue("Set-Cookie").orElseThrow();
        return cookie.substring(0, cookie.indexOf(';'));
    }

    private HttpResponse<String> push(String set) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/ssf/push"))
            .header("Content-Type", "application/secevent+jwt")
            .POST(HttpRequest.BodyPublishers.ofString(set))
            .build();
        return this.http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String cookie) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + this.port + path);
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(MeController.class)
    static class SpringSessionApplication {

        /**
         * Stands in for the OpenID Connect login: stores the authentication of an OIDC
         * user in a new session of Spring Session, the way Spring Security does after a
         * login.
         */
        @Bean
        FilterRegistrationBean<Filter> testLoginFilter() {
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                        FilterChain filterChain) throws ServletException, IOException {
                    String subject = request.getParameter("sub");
                    OidcIdToken idToken = OidcIdToken.withTokenValue("id-token")
                        .issuer(request.getParameter("iss"))
                        .subject(subject)
                        .claim("sid", request.getParameter("sid"))
                        .claim("email", subject + "@example.com")
                        .build();
                    List<GrantedAuthority> authorities = AuthorityUtils.createAuthorityList("OIDC_USER");
                    OidcUser user = new DefaultOidcUser(authorities, idToken);
                    request.getSession(true)
                        .setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                                new SecurityContextImpl(new OAuth2AuthenticationToken(user, authorities, "idp")));
                    response.setStatus(200);
                }
            });
            registration.addUrlPatterns("/test-login");
            // behind the filter of Spring Session, so that the session is one of its
            // store
            registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER + 1);
            return registration;
        }

    }

    @RestController
    static class MeController {

        @GetMapping("/me")
        String me(@AuthenticationPrincipal OidcUser user) {
            return user.getSubject();
        }

    }

}
