package com.datalabel.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** A refused or failed OIDC sign-in: no session, a short page (403 without a role, 401 otherwise), one log line. */
public class OidcFailureHandler implements AuthenticationFailureHandler {

    @Override
    public void onAuthenticationFailure(HttpServletRequest req, HttpServletResponse res, AuthenticationException ex)
            throws IOException {
        String code = ex instanceof OAuth2AuthenticationException oae ? oae.getError().getErrorCode() : "";
        // The user service already logged its own refusals (with sub and username).
        if (!OidcSignInUserService.isOwnCode(code)) {
            SignInLog.refused("oidc", code.isEmpty() ? "authentication_failed" : code, null, null);
        }
        boolean noRole = OidcSignInUserService.NO_ROLE.equals(code);
        res.setStatus(noRole ? HttpServletResponse.SC_FORBIDDEN : HttpServletResponse.SC_UNAUTHORIZED);
        res.setContentType("text/html;charset=utf-8");
        String msg = noRole
                ? "Your account has no LabelHive role (admin or labeler). Ask the site admin for access."
                : "Sign-in failed. <a href=\"" + OidcSecurityConfig.FORM_LOGIN_PATH + "\">Try again</a>.";
        res.getOutputStream().write(("<!doctype html><title>LabelHive</title><h1>LabelHive</h1><p>"
                + msg + "</p>").getBytes(StandardCharsets.UTF_8));
    }
}
