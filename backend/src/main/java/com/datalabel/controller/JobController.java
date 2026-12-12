package com.datalabel.controller;

import com.datalabel.domain.Job;
import com.datalabel.security.CurrentUser;
import com.datalabel.service.ExportService;
import com.datalabel.service.JobService;
import com.datalabel.service.UnitService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/jobs")
public class JobController {

    private final JobService jobs;
    private final UnitService units;
    private final ExportService exporter;
    private final CurrentUser currentUser;
    private final com.datalabel.service.ResultsService results;

    public JobController(JobService jobs, UnitService units,
                         ExportService exporter, CurrentUser currentUser,
                         com.datalabel.service.ResultsService results) {
        this.jobs = jobs; this.units = units;
        this.exporter = exporter; this.currentUser = currentUser;
        this.results = results;
    }

    @GetMapping
    public List<Job> list() { return jobs.list(); }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable Long id) {
        Job j = jobs.get(id);
        return Map.of(
                "job", j,
                "totalUnits", units.total(id),
                "goldUnits", units.goldCount(id)
        );
    }

    @PostMapping
    public Job create(@RequestBody Job job, HttpServletRequest req) {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof com.datalabel.security.ApiTokenAuthentication t && !t.isAccount()) {
            // An account token falls through to the owner below. A service token creates the job and is the only token allowed to drive it afterwards.
            job.setCreatedBy(null);
            job.setCreatedByTokenId(t.tokenId());
        } else {
            var me = currentUser.require(req);
            job.setCreatedBy(me.getId());
            job.setCreatedByTokenId(null);
        }
        job.setId(null);
        return jobs.create(job);
    }

    @PutMapping("/{id}")
    public Job update(@PathVariable Long id, @RequestBody Job patch) {
        return jobs.update(id, patch);
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable Long id) { jobs.delete(id); }

    /**
     * Consensus labels, agreement and gold accuracy per item, without worker identities.
     * Query: {@code after} (cursor from {@code nextCursor}) and {@code limit} (default 500, max 2000).
     */
    @GetMapping("/{id}/results")
    public Map<String, Object> results(@PathVariable Long id,
                                       @RequestParam(required = false) Long after,
                                       @RequestParam(required = false) Integer limit) {
        return results.results(id, after, limit);
    }

    /** Bulk export of a job's labeled data — units with all judgments. */
    @GetMapping("/{id}/export")
    public Map<String, Object> export(@PathVariable Long id) {
        // Real identities only for admin sessions and tokens with includeWorkerIdentity; others get the per-job pseudonym.
        return com.datalabel.security.WorkerIdentityAccess.mayReadWorkerIdentity()
                ? exporter.exportJob(id) : exporter.exportJob(id, false);
    }

    /**
     * Clone a job's configuration. Body (all optional):
     * <pre>{"includeUnits": true, "includeGold": true}</pre>
     */
    @PostMapping("/{id}/clone")
    public Job clone(@PathVariable Long id,
                     @RequestBody(required = false) com.fasterxml.jackson.databind.JsonNode body,
                     HttpServletRequest req) {
        boolean includeUnits = body != null && body.path("includeUnits").asBoolean(false);
        boolean includeGold  = body != null && body.path("includeGold").asBoolean(false);
        var me = currentUser.resolve(req);
        return jobs.clone(id, includeUnits, includeGold, me == null ? null : me.getId());
    }
}
