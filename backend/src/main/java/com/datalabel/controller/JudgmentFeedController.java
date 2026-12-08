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

    @GetMapping(value = "/{id}/results", params = "since")
    public Map<String, Object> results(@PathVariable Long id,
                                       @RequestParam String since,
                                       @RequestParam(required = false) Integer limit) {
        return feed.feed(id, since, limit, com.datalabel.security.WorkerIdentityAccess.mayReadWorkerIdentity());
    }
}
