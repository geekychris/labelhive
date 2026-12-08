package com.datalabel.controller;

import com.datalabel.service.AgreementService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/jobs/{jobId}/reports")
public class ReportController {

    private final AgreementService agreement;

    public ReportController(AgreementService agreement) { this.agreement = agreement; }

    @GetMapping("/agreement")
    public Map<String, Object> agreement(@PathVariable Long jobId) {
        return agreement.jobReport(jobId, com.datalabel.security.WorkerIdentityAccess.mayReadWorkerIdentity());
    }

    @GetMapping("/monitor")
    public Map<String, Object> monitor(@PathVariable Long jobId) {
        return agreement.monitor(jobId, com.datalabel.security.WorkerIdentityAccess.mayReadWorkerIdentity());
    }

    /**
     * Per-worker view of where they disagreed with gold (for self-review or admin audit). It is keyed by the real user
     * id, so only callers who may read worker identities get it: an admin session or a token with
     * {@code includeWorkerIdentity}. Otherwise a token could match these rows to pseudonymised /export rows.
     */
    @GetMapping("/worker/{userId}/gold-mistakes")
    public List<Map<String, Object>> mistakes(@PathVariable Long jobId, @PathVariable Long userId) {
        if (!com.datalabel.security.WorkerIdentityAccess.mayReadWorkerIdentity())
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,
                    "per-worker gold mistakes need a token created with includeWorkerIdentity");
        return agreement.goldMistakes(jobId, userId);
    }
}
