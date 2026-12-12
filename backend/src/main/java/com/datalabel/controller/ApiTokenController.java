package com.datalabel.controller;

import com.datalabel.domain.ApiToken;
import com.datalabel.repository.ApiTokenRepository;
import com.datalabel.security.ApiTokens;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Admin-only (the {@code /api/**} rule) management of job-scoped API tokens. */
@RestController
@RequestMapping("/api/jobs/{jobId}/tokens")
public class ApiTokenController {
    private final ApiTokens tokens;
    private final ApiTokenRepository repo;

    public ApiTokenController(ApiTokens tokens, ApiTokenRepository repo) { this.tokens = tokens; this.repo = repo; }

    /** Token management is session-only: no bearer token may use it (defence in depth beside ApiTokenFilter). */
    @ModelAttribute
    void rejectBearer() {
        if (org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()
                instanceof com.datalabel.security.ApiTokenAuthentication)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN);
    }

    /** Body: {"name": "data-steward"}. The plaintext token is in the response once and cannot be read again. */
    @PostMapping
    public Map<String, Object> issue(@PathVariable Long jobId, @RequestBody Map<String, Object> body) {
        Object rawName = body.get("name");
        String name = rawName instanceof String s ? s : null;
        boolean withIdentity = ApiTokenController.flag(body.get("includeWorkerIdentity"));
        if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
        ApiTokens.Issued i = tokens.issue(name.trim(), jobId, com.datalabel.domain.ApiTokenScope.JOB_READ, withIdentity);
        Map<String, Object> out = summary(i.token());
        out.put("token", i.plaintext());
        return out;
    }

    @GetMapping
    public List<Map<String, Object>> list(@PathVariable Long jobId) {
        return repo.findByJobId(jobId).stream().map(ApiTokenController::summary).toList();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(@PathVariable Long jobId, @PathVariable Long id) {
        boolean ours = repo.findById(id).map(t -> t.getJobId().equals(jobId)).orElse(false);
        if (!ours) return ResponseEntity.notFound().build();
        tokens.revoke(id);
        return ResponseEntity.noContent().build();
    }

    /** Absent/null = false; anything but a JSON boolean is a 400. */
    static boolean flag(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        throw new IllegalArgumentException("includeWorkerIdentity must be true or false");
    }

    private static Map<String, Object> summary(ApiToken t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("name", t.getName());
        m.put("jobId", t.getJobId());
        m.put("includeWorkerIdentity", t.isIncludeWorkerIdentity());
        m.put("revoked", t.isRevoked());
        return m;
    }
}
