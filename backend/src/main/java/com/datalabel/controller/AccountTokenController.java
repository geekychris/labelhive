package com.datalabel.controller;

import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import com.datalabel.repository.ApiTokenRepository;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.security.ApiTokenAuthentication;
import com.datalabel.security.ApiTokens;
import com.datalabel.security.AuditLog;
import com.datalabel.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin-session management of account API tokens ({@code READ_ONLY}, {@code READ_WRITE}): bearer tokens that act as
 * a user on {@code /api/**}. The plaintext is returned once, at issue; only its SHA-256 is stored. A bearer token
 * can never reach this route ({@code ApiTokenFilter} and this controller both refuse it with 403).
 */
@RestController
@RequestMapping("/api/account-tokens")
public class AccountTokenController {
    static final int DEFAULT_DAYS = 90;
    static final int MAX_DAYS = 365;

    private final ApiTokens tokens;
    private final ApiTokenRepository repo;
    private final AppUserRepository users;
    private final CurrentUser currentUser;

    public AccountTokenController(ApiTokens tokens, ApiTokenRepository repo, AppUserRepository users, CurrentUser currentUser) {
        this.tokens = tokens; this.repo = repo; this.users = users; this.currentUser = currentUser;
    }

    /** Body: {"name", "scope": READ_ONLY|READ_WRITE, "ownerUserId"?, "expiresInDays"? (1..365, default 90), "includeWorkerIdentity"?}. */
    @PostMapping
    public Map<String, Object> issue(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        var admin = sessionAdmin(req);
        Object rawName = body.get("name");
        String name = rawName instanceof String s ? s.trim() : "";
        if (name.isEmpty()) throw new IllegalArgumentException("name is required");
        if (name.length() > 128) throw new IllegalArgumentException("name is too long");
        ApiTokenScope scope = scopeOf(body.get("scope"));
        Long ownerId = admin.getId();
        if (body.get("ownerUserId") != null) {
            if (!(body.get("ownerUserId") instanceof Number n) || n.doubleValue() != n.longValue())
                throw new IllegalArgumentException("ownerUserId must be a user id");
            ownerId = n.longValue();
        }
        if (users.findById(ownerId).isEmpty()) throw new IllegalArgumentException("unknown ownerUserId");
        int days = DEFAULT_DAYS;
        if (body.get("expiresInDays") != null) {
            if (!(body.get("expiresInDays") instanceof Integer i)) throw new IllegalArgumentException("expiresInDays must be an integer");
            days = i;
        }
        if (days < 1 || days > MAX_DAYS) throw new IllegalArgumentException("expiresInDays must be 1.." + MAX_DAYS);
        boolean withIdentity = ApiTokenController.flag(body.get("includeWorkerIdentity"));
        ApiTokens.Issued i = tokens.issueAccount(name, scope, ownerId, admin.getId(), Duration.ofDays(days), withIdentity);
        AuditLog.tokenCreated(i.token().getId(), scope.name(), ownerId, admin.getId(), String.valueOf(i.token().getExpiresAt()));
        Map<String, Object> out = summary(i.token());
        out.put("token", i.plaintext());
        return out;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        rejectBearer();
        return repo.findByScopeIn(List.of(ApiTokenScope.READ_ONLY, ApiTokenScope.READ_WRITE)).stream()
                .map(AccountTokenController::summary).toList();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(@PathVariable Long id, HttpServletRequest req) {
        var admin = sessionAdmin(req);
        ApiToken t = repo.findById(id).filter(ApiToken::isAccount).orElse(null);
        if (t == null) return ResponseEntity.notFound().build();
        boolean first = !t.isRevoked();
        tokens.revoke(id, admin.getId());
        if (first) AuditLog.tokenRevoked(id, t.getScope().name(), t.getOwnerUserId(), admin.getId());
        return ResponseEntity.noContent().build();
    }

    private static void rejectBearer() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof ApiTokenAuthentication)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private com.datalabel.domain.AppUser sessionAdmin(HttpServletRequest req) {
        rejectBearer();
        return currentUser.require(req);
    }

    private static ApiTokenScope scopeOf(Object v) {
        if (v instanceof String s) {
            try {
                ApiTokenScope sc = ApiTokenScope.valueOf(s);
                if (sc.isAccount()) return sc;
            } catch (IllegalArgumentException ignored) { /* falls through */ }
        }
        throw new IllegalArgumentException("scope must be READ_ONLY or READ_WRITE");
    }

    private static Map<String, Object> summary(ApiToken t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("name", t.getName());
        m.put("scope", t.getScope());
        m.put("ownerUserId", t.getOwnerUserId());
        m.put("createdByUserId", t.getCreatedByUserId());
        m.put("includeWorkerIdentity", t.isIncludeWorkerIdentity());
        m.put("expiresAt", t.getExpiresAt());
        m.put("revoked", t.isRevoked());
        m.put("revokedAt", t.getRevokedAt());
        m.put("revokedByUserId", t.getRevokedByUserId());
        return m;
    }
}
