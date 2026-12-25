package org.easyssf.examples.authorizationserver;

import java.net.URI;
import java.security.Principal;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * The account page of a user at the authorization server: the two things that make it
 * send a security event.
 */
@RestController
class AccountController {

    private final InMemoryUserDetailsManager users;

    private final SecurityEvents securityEvents;

    AccountController(InMemoryUserDetailsManager users, SecurityEvents securityEvents) {
        this.users = users;
        this.securityEvents = securityEvents;
    }

    @GetMapping(path = "/", produces = MediaType.TEXT_HTML_VALUE)
    String account(Principal user, HttpSession session, CsrfToken csrfToken,
            @RequestParam(name = "changed", required = false) String changed) {
        return """
                <!doctype html>
                <html lang="en">
                <head><meta charset="utf-8"><title>SSF example authorization server</title></head>
                <body>
                <h1>Account of %s</h1>
                <table>
                <tr><td>Session (sid)</td><td><code>%s</code></td></tr>
                </table>
                %s
                <h2>End this session</h2>
                <p>The authorization server tells its clients with a <code>session-revoked</code> event, and
                they end the sessions they started with this one.</p>
                <form method="post" action="/logout">
                <input type="hidden" name="%s" value="%s">
                <button type="submit">Log out</button>
                </form>
                <h2>Change the password</h2>
                <p>The authorization server tells its clients with a <code>credential-change</code> event, and
                they end all sessions of the user. This session stays.</p>
                <form method="post" action="/account/password">
                <input type="hidden" name="%s" value="%s">
                <label>Current password <input type="password" name="currentPassword" required></label>
                <label>New password <input type="password" name="newPassword" required></label>
                <button type="submit">Change password</button>
                </form>
                </body>
                </html>
                """.formatted(escape(user.getName()), escape(SecurityEvents.sid(session.getId())),
                (changed != null) ? "<p><strong>The password was changed.</strong></p>" : "",
                escape(csrfToken.getParameterName()), escape(csrfToken.getToken()),
                escape(csrfToken.getParameterName()), escape(csrfToken.getToken()));
    }

    @PostMapping("/account/password")
    ResponseEntity<Void> changePassword(Principal user, @RequestParam String currentPassword,
            @RequestParam String newPassword) {
        // the user details manager changes the password of the user that is logged in
        this.users.changePassword(currentPassword, "{noop}" + newPassword);
        this.securityEvents.passwordChanged(user.getName());
        return ResponseEntity.status(303).location(URI.create("/?changed")).build();
    }

    private static String escape(String value) {
        return (value != null) ? HtmlUtils.htmlEscape(value) : "";
    }

}
