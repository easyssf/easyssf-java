package org.easyssf.examples.authorizationserver;

import java.io.IOException;
import java.net.CookieManager;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The authorization server as its client sees it: a token of its own to manage a stream,
 * a user that logs in, and the events about that user in the stream.
 */
@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT)
class ExampleAuthorizationServerApplicationTests {

    private static final int PORT = freePort();

    private static final String ISSUER = "http://localhost:" + PORT;

    private static final String REDIRECT_URI = "http://localhost:9001/login/oauth2/code/example";

    private static final String CLIENT = "Basic " + Base64.getEncoder()
        .encodeToString("example-oauth2-client:example-oauth2-client-secret".getBytes(StandardCharsets.UTF_8));

    private static final String CODE_VERIFIER = "a-code-verifier-of-at-least-forty-three-characters";

    private static final String AUDIT_CLIENT = "Basic " + Base64.getEncoder()
        .encodeToString("example-audit-client:example-audit-client-secret".getBytes(StandardCharsets.UTF_8));

    private static final String POLL_STREAM = "{\"delivery\":{\"method\":\"urn:ietf:rfc:8936\"},\"events_requested\":["
            + "\"https://schemas.openid.net/secevent/caep/event-type/session-revoked\","
            + "\"https://schemas.openid.net/secevent/caep/event-type/credential-change\"]}";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("ISSUER", () -> ISSUER);
    }

    @Test
    void refusesStreamManagementWithoutAnAccessTokenOfTheRightScope() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        assertThat(send(http, "GET", "/streams", null, null).statusCode()).isEqualTo(401);
        assertThat(send(http, "GET", "/streams", "Bearer no-token-of-this-server", null).statusCode()).isEqualTo(401);
        // a token of the client, but not one for the transmitter (RFC 6750, section 3.1)
        HttpResponse<String> other = send(http, "GET", "/streams", "Bearer " + clientCredentialsToken(http, "profile"),
                null);
        assertThat(other.statusCode()).isEqualTo(403);
        assertThat(other.headers().firstValue("WWW-Authenticate")).hasValue("Bearer error=\"insufficient_scope\"");
        // a token to read with does not create a stream
        String read = "Bearer " + clientCredentialsToken(http, "ssf.read");
        assertThat(send(http, "POST", "/streams", read, POLL_STREAM).statusCode()).isEqualTo(403);
        assertThat(send(http, "POST", "/verify", read, "{\"stream_id\":\"any\"}").statusCode()).isEqualTo(403);
        assertThat(send(http, "GET", "/streams", read, null).statusCode()).isEqualTo(200);
    }

    @Test
    void givesEveryReceiverWhatItIsConfiguredFor() throws Exception {
        HttpClient audit = HttpClient.newHttpClient();
        HttpResponse<String> granted = form(audit, "/oauth2/token", AUDIT_CLIENT,
                "grant_type=client_credentials&scope=ssf.manage");
        assertThat(granted.statusCode()).isEqualTo(200);
        String token = "Bearer " + find(granted.body(), "\"access_token\":\"([^\"]+)\"");

        // the audit service may poll, and nothing else
        HttpResponse<String> push = send(audit, "POST", "/streams", token,
                "{\"delivery\":{\"method\":\"urn:ietf:rfc:8935\",\"endpoint_url\":\"https://audit.example/push\"}}");
        assertThat(push.statusCode()).isEqualTo(400);

        // it asks for both events and is told about passwords only
        HttpResponse<String> created = send(audit, "POST", "/streams", token, POLL_STREAM);
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.body()).contains("\"aud\":[\"https://audit.example\"]")
            .contains(
                    "\"events_supported\":[\"https://schemas.openid.net/secevent/caep/event-type/credential-change\"]")
            .contains(
                    "\"events_delivered\":[\"https://schemas.openid.net/secevent/caep/event-type/credential-change\"]");
        String streamId = find(created.body(), "\"stream_id\":\"([^\"]+)\"");
        try {
            HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
            login(browser, "alice", "alice");
            // a session ends: nothing for the audit service
            assertThat(form(browser, "/logout", "_csrf=" + csrf(send(browser, "GET", "/", null, null).body()))
                .statusCode()).isEqualTo(302);
            assertThat(send(audit, "POST", "/poll/" + streamId, token, "{}").body()).contains("\"sets\":{}");
        }
        finally {
            assertThat(send(audit, "DELETE", "/streams?stream_id=" + streamId, token, null).statusCode())
                .isEqualTo(204);
        }
    }

    @Test
    void refusesATokenAUserGotForTheClient() throws Exception {
        HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        login(browser, "alice", "alice");
        String tokens = tokens(browser, "openid ssf.manage");
        // the access token has the scope, but it is alice's and not the client's
        assertThat(claims(find(tokens, "\"access_token\":\"([^\"]+)\""))).contains("ssf.manage")
            .contains("\"sub\":\"alice\"");
        HttpResponse<String> response = send(HttpClient.newHttpClient(), "GET", "/streams",
                "Bearer " + find(tokens, "\"access_token\":\"([^\"]+)\""), null);
        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void isAnOpenIdProviderWithAClientThatHasToProveItsCodeRequest() throws Exception {
        HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        login(browser, "alice", "alice");
        // without PKCE no code (RFC 7636)
        HttpResponse<String> refused = send(browser, "GET",
                "/oauth2/authorize?response_type=code&client_id=example-oauth2-client&scope=openid&state=state"
                        + "&redirect_uri=" + URLEncoder.encode(REDIRECT_URI, StandardCharsets.UTF_8),
                null, null);
        assertThat(refused.headers().firstValue("Location").orElseThrow()).contains("error=invalid_request")
            .doesNotContain("code=");
        // a redirect URI that is not registered gets no redirect at all
        assertThat(send(browser, "GET",
                "/oauth2/authorize?response_type=code&client_id=example-oauth2-client&scope=openid&state=state"
                        + "&redirect_uri="
                        + URLEncoder.encode("http://localhost:9001/elsewhere", StandardCharsets.UTF_8),
                null, null)
            .statusCode()).isEqualTo(400);

        String metadata = send(browser, "GET", "/.well-known/openid-configuration", null, null).body();
        assertThat(metadata).contains("\"end_session_endpoint\":\"" + ISSUER + "/connect/logout\"")
            .contains("\"userinfo_endpoint\":\"" + ISSUER + "/userinfo\"")
            .contains("\"S256\"");
        String idToken = claims(find(tokens(browser, "openid profile"), "\"id_token\":\"([^\"]+)\""));
        assertThat(idToken).contains("\"sub\":\"alice\"")
            .contains("\"preferred_username\":\"alice\"")
            .contains("\"name\":\"Alice\"")
            .contains("\"aud\":\"example-oauth2-client\"")
            .contains("\"sid\":");
    }

    @Test
    void publishesTheTransmitterNextToTheAuthorizationServer() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> ssf = send(http, "GET", "/.well-known/ssf-configuration", null, null);
        assertThat(ssf.statusCode()).isEqualTo(200);
        assertThat(ssf.body()).contains("\"issuer\":\"" + ISSUER + "\"")
            .contains("\"configuration_endpoint\":\"" + ISSUER + "/streams\"")
            .contains("urn:ietf:rfc:6749");
        HttpResponse<String> oidc = send(http, "GET", "/.well-known/openid-configuration", null, null);
        assertThat(oidc.statusCode()).isEqualTo(200);
        assertThat(oidc.body()).contains("\"issuer\":\"" + ISSUER + "\"");
        // one key for ID tokens and SETs
        assertThat(kid(send(http, "GET", "/jwks", null, null).body()))
            .isEqualTo(kid(send(http, "GET", "/oauth2/jwks", null, null).body()));
    }

    @Test
    void tellsTheClientWhenTheSessionOfAUserEndsAndWhenTheirPasswordChanges() throws Exception {
        HttpClient receiver = HttpClient.newHttpClient();
        String token = "Bearer " + clientCredentialsToken(receiver, "ssf.manage");
        HttpResponse<String> created = send(receiver, "POST", "/streams", token, POLL_STREAM);
        assertThat(created.statusCode()).isEqualTo(201);
        // the receiver is the client
        assertThat(created.body()).contains("\"aud\":[\"example-oauth2-client\"]");
        String poll = "/poll/" + find(created.body(), "\"stream_id\":\"([^\"]+)\"");

        HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        login(browser, "bob", "bob");
        String sid = find(idTokenClaims(browser), "\"sid\":\"([^\"]+)\"");
        assertThat(send(receiver, "POST", poll, token, "{\"returnImmediately\":true}").body()).contains("\"sets\":{}");

        // the password changes: an event about the user
        String account = send(browser, "GET", "/", null, null).body();
        assertThat(account).contains("Account of bob").contains(sid);
        HttpResponse<String> changed = form(browser, "/account/password",
                "currentPassword=bob&newPassword=bob2&_csrf=" + csrf(account));
        assertThat(changed.statusCode()).isEqualTo(303);
        String credentialChange = claimsOfTheOnlySet(send(receiver, "POST", poll, token, "{}").body());
        assertThat(credentialChange).contains("caep/event-type/credential-change")
            .contains("\"iss\":\"" + ISSUER + "\"")
            .contains("\"sub\":\"bob\"")
            .contains("\"aud\":\"example-oauth2-client\"");

        // the user logs out: an event about the session the ID token named
        String jti = find(credentialChange, "\"jti\":\"([^\"]+)\"");
        assertThat(form(browser, "/logout", "_csrf=" + csrf(send(browser, "GET", "/", null, null).body())).statusCode())
            .isEqualTo(302);
        String sessionRevoked = claimsOfTheOnlySet(
                send(receiver, "POST", poll, token, "{\"ack\":[\"" + jti + "\"]}").body());
        assertThat(sessionRevoked).contains("caep/event-type/session-revoked")
            .contains("\"sub\":\"bob\"")
            .contains("\"format\":\"opaque\"")
            .contains("\"id\":\"" + sid + "\"");

        // and the new password is the one that logs in
        login(browser, "bob", "bob2");
    }

    private static void login(HttpClient browser, String username, String password) throws Exception {
        String loginPage = send(browser, "GET", "/login", null, null).body();
        HttpResponse<String> response = form(browser, "/login",
                "username=" + username + "&password=" + password + "&_csrf=" + csrf(loginPage));
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElseThrow()).doesNotContain("error");
    }

    private static String idTokenClaims(HttpClient browser) throws Exception {
        return claims(find(tokens(browser, "openid"), "\"id_token\":\"([^\"]+)\""));
    }

    /**
     * The authorization code flow of the client for the user that is logged in.
     * @return the token response
     */
    private static String tokens(HttpClient browser, String scope) throws Exception {
        HttpResponse<String> authorized = send(browser, "GET",
                "/oauth2/authorize?response_type=code&client_id=example-oauth2-client&state=state&scope="
                        + URLEncoder.encode(scope, StandardCharsets.UTF_8)
                        // the authorization server asks the client for PKCE (RFC 7636)
                        + "&code_challenge_method=S256&code_challenge=" + challenge(CODE_VERIFIER) + "&redirect_uri="
                        + URLEncoder.encode(REDIRECT_URI, StandardCharsets.UTF_8),
                null, null);
        assertThat(authorized.statusCode()).isEqualTo(302);
        String code = find(authorized.headers().firstValue("Location").orElseThrow(), "[?&]code=([^&]+)");
        HttpResponse<String> tokens = form(HttpClient.newHttpClient(), "/oauth2/token", CLIENT,
                "grant_type=authorization_code&code=" + code + "&code_verifier=" + CODE_VERIFIER + "&redirect_uri="
                        + URLEncoder.encode(REDIRECT_URI, StandardCharsets.UTF_8));
        assertThat(tokens.statusCode()).as(tokens.body()).isEqualTo(200);
        return tokens.body();
    }

    private static String challenge(String verifier) throws Exception {
        return Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    }

    private static String clientCredentialsToken(HttpClient http, String scope) throws Exception {
        HttpResponse<String> response = form(http, "/oauth2/token", CLIENT,
                "grant_type=client_credentials&scope=" + scope);
        assertThat(response.statusCode()).isEqualTo(200);
        return find(response.body(), "\"access_token\":\"([^\"]+)\"");
    }

    private static String claimsOfTheOnlySet(String pollResponse) {
        Matcher sets = Pattern.compile("\"sets\":\\{\"[^\"]+\":\"([^\"]+)\"\\}").matcher(pollResponse);
        assertThat(sets.find()).as("one SET in " + pollResponse).isTrue();
        return claims(sets.group(1));
    }

    private static String claims(String jwt) {
        return new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8);
    }

    private static String kid(String jwkSet) {
        return find(jwkSet, "\"kid\":\"([^\"]+)\"");
    }

    private static String csrf(String page) {
        return find(page, "name=\"_csrf\"[^>]*value=\"([^\"]+)\"");
    }

    private static String find(String text, String pattern) {
        Matcher matcher = Pattern.compile(pattern).matcher(text);
        assertThat(matcher.find()).as(pattern + " in " + text).isTrue();
        return matcher.group(1);
    }

    private static HttpResponse<String> form(HttpClient http, String path, String form) throws Exception {
        return form(http, path, null, form);
    }

    private static HttpResponse<String> form(HttpClient http, String path, String authorization, String form)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(ISSUER + path))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> send(HttpClient http, String method, String path, String authorization,
            String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(ISSUER + path))
            .method(method,
                    (body != null) ? HttpRequest.BodyPublishers.ofString(body) : HttpRequest.BodyPublishers.noBody());
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static int freePort() {
        // on the loopback address, where the test connects: a wildcard probe is handed a
        // port something else listens on there, and the test then talks to that
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

}
