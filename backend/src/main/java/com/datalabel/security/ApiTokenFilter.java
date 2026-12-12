package com.datalabel.security;

import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import com.datalabel.domain.AppUser;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.repository.JobRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bearer-token sign-in for service callers. A request with {@code Authorization: Bearer lh_...}
 * must carry a valid, unrevoked token (else 401); it never creates a session.
 * <ul>
 *   <li>{@code JOB_READ}: GET only, under {@code /api/jobs/{its job}}, except the task feed and token admin.</li>
 *   <li>{@code SERVICE}: {@code POST /api/jobs}, and on a job <em>that token created</em>: read the job, its units and
 *       results, bulk-import units and archive or un-archive units by external id. Nothing else (no tasks, tokens, users, admin, clone, update, delete, export).</li>
 *   <li>{@code READ_ONLY} / {@code READ_WRITE} (account tokens): authenticated as the token's owner, with the owner's
 *       <em>current</em> role (read on each request). {@code READ_ONLY} is GET/HEAD only and never the task feed
 *       (fetching a task records an assignment). {@code READ_WRITE} may also reach {@code /sse} and {@code /mcp}.</li>
 * </ul>
 * For every kind, token management ({@code /api/tokens}, {@code /api/account-tokens}, {@code /api/jobs/{id}/tokens}) and
 * {@code /api/admin} stay session-only, so a leaked token cannot mint more access. A bearer request whose path has a
 * {@code %}, {@code ;}, backslash or {@code //} is 403 (MVC decodes the path, this filter matches it raw). Anything else is 403.
 * An expired, revoked, unknown or ownerless token is 401. Refusals are logged on {@link AuditLog}, never the token.
 */
public class ApiTokenFilter extends OncePerRequestFilter {
    private static final Pattern JOB_PATH = Pattern.compile("^/api/jobs/(\\d+)(/.*)?$");
    private static final Pattern UNIT_PATH = Pattern.compile("^/units/\\d+$");
    private static final Pattern JOB_TOKENS = Pattern.compile("^/api/jobs/[^/]+/tokens(/.*)?$");
    private static final Pattern JOB_TASKS = Pattern.compile("^/api/jobs/[^/]+/tasks(/.*)?$");

    private final ApiTokens tokens;
    private final JobRepository jobs;
    private final AppUserRepository users;

    public ApiTokenFilter(ApiTokens tokens) { this(tokens, null, null); }

    public ApiTokenFilter(ApiTokens tokens, JobRepository jobs) { this(tokens, jobs, null); }

    public ApiTokenFilter(ApiTokens tokens, JobRepository jobs, AppUserRepository users) {
        this.tokens = tokens; this.jobs = jobs; this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String header = req.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            chain.doFilter(req, res);
            return;
        }
        ApiToken t = tokens.find(header.substring(7).trim()).orElse(null);
        String why = t == null ? "invalid" : t.isRevoked() ? "revoked" : tokens.expired(t) ? "expired" : null;
        if (why != null) {
            SignInLog.refused("api-token", "invalid_or_revoked", null, null);
            AuditLog.tokenRefused(why, t == null ? null : t.getId());
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        AppUser owner = null;
        if (t.isAccount()) {
            owner = t.getOwnerUserId() == null || users == null ? null : users.findById(t.getOwnerUserId()).orElse(null);
            if (owner == null || owner.getRole() == null) {
                AuditLog.tokenRefused("owner_missing", t.getId());
                res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
        }
        if (!allowed(t, req)) {
            AuditLog.tokenDenied(t.getId(), String.valueOf(t.getScope()), req.getMethod(),
                    req.getRequestURI().substring(req.getContextPath().length()));
            res.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        // A fresh context, never the one the holder already has: that object can be the signed-in session's stored
        // context, and setting the token on it would save the token's authority into the browser session.
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(owner == null ? new ApiTokenAuthentication(t) : new ApiTokenAuthentication(t, owner.getRole()));
        SecurityContextHolder.setContext(ctx);
        try {
            chain.doFilter(req, res);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private static boolean under(String rest, String prefix) {
        return rest.equals(prefix) || rest.startsWith(prefix + "/");
    }

    private boolean allowed(ApiToken t, HttpServletRequest req) {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        String method = req.getMethod();
        // Matching is on the raw URI, but Spring MVC decodes it: /api/%74okens is /api/tokens. Refuse any encoded,
        // parameterised, backslash or empty-segment path for a bearer caller instead of trying to decode it here.
        if (path.indexOf('%') >= 0 || path.indexOf(';') >= 0 || path.indexOf('\\') >= 0 || path.contains("//")) return false;
        if (tokenManagement(path)) return false;
        if (t.isAccount()) return accountAllowed(t.getScope(), method, path);
        if (t.getScope() == ApiTokenScope.SERVICE) return serviceAllowed(t, method, path);
        if (!"GET".equals(method) || t.getJobId() == null) return false;
        Matcher m = JOB_PATH.matcher(path);
        if (!m.matches() || !t.getJobId().toString().equals(m.group(1))) return false;
        String rest = m.group(2);
        return rest == null || !(under(rest, "/tasks") || under(rest, "/tokens"));
    }

    /** Token, user and admin management is for signed-in admins only, whatever the token. */
    private static boolean tokenManagement(String path) {
        return under(path, "/api/tokens") || under(path, "/api/account-tokens") || under(path, "/api/admin")
                || JOB_TOKENS.matcher(path).matches();
    }

    private static boolean accountAllowed(ApiTokenScope scope, String method, String path) {
        boolean api = path.startsWith("/api/");
        boolean mcp = under(path, "/sse") || under(path, "/mcp");
        if (scope == ApiTokenScope.READ_ONLY) {
            return api && ("GET".equals(method) || "HEAD".equals(method)) && !JOB_TASKS.matcher(path).matches();
        }
        return api || mcp;
    }

    private boolean serviceAllowed(ApiToken t, String method, String path) {
        if ("POST".equals(method) && path.matches("^/api/jobs/?$")) return true;
        Matcher m = JOB_PATH.matcher(path);
        if (!m.matches()) return false;
        String rest = m.group(2) == null ? "" : m.group(2);
        if (rest.endsWith("/") && rest.length() > 1) rest = rest.substring(0, rest.length() - 1);
        boolean route =
                ("GET".equals(method) && (rest.isEmpty() || rest.equals("/units") || rest.equals("/results")
                        || UNIT_PATH.matcher(rest).matches()))
                || ("POST".equals(method) && (rest.equals("/units/bulk") || rest.equals("/units/archive") || rest.equals("/units/unarchive")));
        if (!route || jobs == null) return false;
        long jobId = Long.parseLong(m.group(1));
        return jobs.findById(jobId).map(j -> t.getId() != null && t.getId().equals(j.getCreatedByTokenId())).orElse(false);
    }
}
