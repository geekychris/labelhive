package com.datalabel.controller;

import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import com.datalabel.repository.ApiTokenRepository;
import com.datalabel.security.ApiTokens;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin-session management of {@code SERVICE} tokens (which create and drive their own jobs). A bearer token can
 * never reach this route: {@code ApiTokenFilter} refuses it with 403.
 */
@RestController
@RequestMapping("/api/tokens")
public class ServiceTokenController {
    private final ApiTokens tokens;
    private final ApiTokenRepository repo;

    public ServiceTokenController(ApiTokens tokens, ApiTokenRepository repo) { this.tokens = tokens; this.repo = repo; }

    /** Token management is session-only: no bearer token may use it (defence in depth beside ApiTokenFilter). */
    @ModelAttribute
    void rejectBearer() {
        if (org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()
                instanceof com.datalabel.security.ApiTokenAuthentication)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
    }

    /** Body: {"name": "survey-app"}. The plaintext token is in the response once and cannot be read again. */
    @PostMapping
    public Map<String, Object> issue(@RequestBody Map<String, Object> body) {
        Object rawName = body.get("name");
        String name = rawName instanceof String s ? s : null;
        boolean withIdentity = ApiTokenController.flag(body.get("includeWorkerIdentity"));
        if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
        ApiTokens.Issued i = tokens.issue(name.trim(), null, ApiTokenScope.SERVICE, withIdentity);
        Map<String, Object> out = summary(i.token());
        out.put("token", i.plaintext());
        return out;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return repo.findByScope(ApiTokenScope.SERVICE).stream().map(ServiceTokenController::summary).toList();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(@PathVariable Long id) {
        boolean ours = repo.findById(id).map(ApiToken::isService).orElse(false);
        if (!ours) return ResponseEntity.notFound().build();
        tokens.revoke(id);
        return ResponseEntity.noContent().build();
    }

    private static Map<String, Object> summary(ApiToken t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("name", t.getName());
        m.put("scope", t.getScope());
        m.put("includeWorkerIdentity", t.isIncludeWorkerIdentity());
        m.put("revoked", t.isRevoked());
        return m;
    }
}
