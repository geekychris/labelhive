package com.datalabel.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import java.net.URI;

/**
 * {@code GET /login}: the single sign-in page for every mode. A username/password form when local
 * accounts are on, a link to the provider when OIDC is on, both when both. With OIDC only it goes
 * straight to the provider.
 */
@RestController
@Profile("!debug")
public class LoginController {

    private final SignInMode mode;
    private final OidcProperties oidc;

    public LoginController(SignInMode mode, OidcProperties oidc) {
        this.mode = mode;
        this.oidc = oidc;
    }

    @GetMapping(value = "/login", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> login(HttpServletRequest req) {
        if (mode.oidc() && !mode.local()) {
            return ResponseEntity.status(302).header("Location", OidcSecurityConfig.LOGIN_PATH).build();
        }
        StringBuilder b = new StringBuilder("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Sign in - LabelHive</title>")
                .append("<style>body{font:16px system-ui,sans-serif;max-width:22rem;margin:4rem auto;padding:0 1rem}")
                .append("label,input,button,a.b{display:block;width:100%;box-sizing:border-box;margin:.4rem 0}")
                .append("input,button,a.b{padding:.5rem;font:inherit}a.b{text-align:center;border:1px solid #888;border-radius:4px;text-decoration:none}")
                .append(".err{color:#b00020}</style></head><body><h1>LabelHive</h1>");
        if (req.getParameter("error") != null) b.append("<p class=\"err\">Sign-in failed: wrong username or password.</p>");
        if (req.getParameter("logout") != null) b.append("<p>You are signed out.</p>");
        if (mode.local()) {
            Object t = req.getAttribute(CsrfToken.class.getName());
            if (t == null) t = req.getAttribute("_csrf");
            b.append("<form method=\"post\" action=\"/login\">");
            if (t instanceof CsrfToken csrf) {
                b.append("<input type=\"hidden\" name=\"").append(HtmlUtils.htmlEscape(csrf.getParameterName()))
                        .append("\" value=\"").append(HtmlUtils.htmlEscape(csrf.getToken())).append("\">");
            }
            b.append("<label for=\"username\">Username</label><input id=\"username\" name=\"username\" autocomplete=\"username\" required autofocus>")
                    .append("<label for=\"password\">Password</label><input id=\"password\" name=\"password\" type=\"password\" autocomplete=\"current-password\" required>")
                    .append("<button type=\"submit\">Sign in</button></form>");
        }
        if (mode.oidc()) {
            b.append("<a class=\"b\" href=\"").append(OidcSecurityConfig.LOGIN_PATH).append("\">Sign in with ")
                    .append(HtmlUtils.htmlEscape(providerName())).append("</a>");
        }
        b.append("</body></html>");
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(b.toString());
    }

    private String providerName() {
        try {
            String h = URI.create(oidc.getIssuer()).getHost();
            return h == null ? "your provider" : h;
        } catch (IllegalArgumentException e) {
            return "your provider";
        }
    }
}
