package com.datalabel.controller;

import com.datalabel.service.JudgmentFeedService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Incremental judgments for callers: {@code GET /api/jobs/{id}/results?since=<cursor>&limit=N}. Selected by the
 * presence of {@code since} (empty = from the start); without it {@link JobController#results} serves the
 * unchanged consensus report on the same route.
 */
@RestController
@RequestMapping("/api/jobs")
public class JudgmentFeedController {
    private final JudgmentFeedService feed;

    public JudgmentFeedController(JudgmentFeedService feed) { this.feed = feed; }

    /**
     * Real worker identity only for a signed-in admin session or a token created with includeWorkerIdentity=true.
     * Tokens carry ROLE_ADMIN for routing, so the role alone proves nothing: the authentication type decides.
     */
    static boolean mayReadWorkerIdentity() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof com.datalabel.security.ApiTokenAuthentication t) return t.includeWorkerIdentity();
        return auth != null && auth.isAuthenticated()
                && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    @GetMapping(value = "/{id}/results", params = "since")
    public Map<String, Object> results(@PathVariable Long id,
                                       @RequestParam String since,
                                       @RequestParam(required = false) Integer limit) {
        return feed.feed(id, since, limit, mayReadWorkerIdentity());
    }
}
