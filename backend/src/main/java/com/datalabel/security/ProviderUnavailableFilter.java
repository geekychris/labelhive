package com.datalabel.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * In front of the authorization redirect: when discovery fails the user gets a short 503 page,
 * not the redirect filter's bare 500. The cause is in the log ({@code signin unavailable}).
 */
public class ProviderUnavailableFilter extends OncePerRequestFilter {

    private final LazyOidcClientRegistrationRepository repo;

    public ProviderUnavailableFilter(LazyOidcClientRegistrationRepository repo) { this.repo = repo; }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        return !req.getRequestURI().startsWith(req.getContextPath() + "/oauth2/authorization/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (repo.registration() == null) {
            res.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            res.setHeader("Retry-After", "5");
            res.setContentType("text/html;charset=utf-8");
            res.getOutputStream().write(("<!doctype html><title>LabelHive</title><h1>LabelHive</h1>"
                    + "<p>Sign-in is temporarily unavailable, try again.</p>"
                    + "<p><a href=\"/login\">Try again</a></p>").getBytes(StandardCharsets.UTF_8));
            return;
        }
        chain.doFilter(req, res);
    }
}
