package com.datalabel.security;

import com.datalabel.domain.ApiToken;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bearer-token sign-in for service callers. A request with {@code Authorization: Bearer lh_...}
 * must carry a valid, unrevoked token (else 401). A token is read-only (GET) and limited to
 * {@code /api/jobs/{its job}} and below, except the task feed and token admin (else 403). It never creates a session.
 */
public class ApiTokenFilter extends OncePerRequestFilter {
    private static final Pattern JOB_PATH = Pattern.compile("^/api/jobs/(\\d+)(/.*)?$");

    private final ApiTokens tokens;

    public ApiTokenFilter(ApiTokens tokens) { this.tokens = tokens; }

    /** Authentication for a token: carries the token's job and the ADMIN role the read-only routes need. */
    static final class TokenAuthentication extends AbstractAuthenticationToken {
        private final ApiToken token;
        TokenAuthentication(ApiToken token) {
            super(AuthorityUtils.createAuthorityList("ROLE_ADMIN"));
            this.token = token;
            setAuthenticated(true);
        }
        @Override public Object getCredentials() { return ""; }
        @Override public Object getPrincipal() { return "api-token:" + token.getId(); }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String header = req.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            chain.doFilter(req, res);
            return;
        }
        ApiToken t = tokens.authenticate(header.substring(7).trim()).orElse(null);
        if (t == null) {
            SignInLog.refused("api-token", "invalid_or_revoked", null, null);
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        if (!allowed(t, req)) {
            res.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        SecurityContextHolder.getContext().setAuthentication(new TokenAuthentication(t));
        chain.doFilter(req, res);
    }

    private static boolean under(String rest, String prefix) {
        return rest.equals(prefix) || rest.startsWith(prefix + "/");
    }

    private static boolean allowed(ApiToken t, HttpServletRequest req) {
        if (!"GET".equals(req.getMethod())) return false;
        String path = req.getRequestURI().substring(req.getContextPath().length());
        Matcher m = JOB_PATH.matcher(path);
        if (!m.matches() || !t.getJobId().toString().equals(m.group(1))) return false;
        String rest = m.group(2);
        return rest == null || !(under(rest, "/tasks") || under(rest, "/tokens"));
    }
}
