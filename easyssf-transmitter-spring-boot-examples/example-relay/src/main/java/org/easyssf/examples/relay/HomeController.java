package org.easyssf.examples.relay;

import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

@RestController
class HomeController {

    @GetMapping(path = "/", produces = MediaType.TEXT_HTML_VALUE)
    String home(@AuthenticationPrincipal OidcUser user, CsrfToken csrfToken) {
        return """
                <!doctype html>
                <html lang="en">
                <head><meta charset="utf-8"><title>SSF example relay</title></head>
                <body>
                <h1>Hello %s</h1>
                <table>
                <tr><td>Subject (sub)</td><td><code>%s</code></td></tr>
                <tr><td>Session at the authorization server (sid)</td><td><code>%s</code></td></tr>
                </table>
                <p>Log out or change your password on the
                <a href="%s" target="_blank">account page of the authorization server</a>: this application
                hears of it, ends your session here, and tells the services behind it.</p>
                <form method="post" action="/logout">
                <input type="hidden" name="%s" value="%s">
                <button type="submit">Log out here (and at the authorization server)</button>
                </form>
                </body>
                </html>
                """.formatted(escape((user.getFullName() != null) ? user.getFullName() : user.getSubject()),
                escape(user.getSubject()), escape(user.getClaimAsString("sid")), escape(user.getIssuer() + "/"),
                escape(csrfToken.getParameterName()), escape(csrfToken.getToken()));
    }

    private static String escape(String value) {
        return (value != null) ? HtmlUtils.htmlEscape(value) : "";
    }

}
