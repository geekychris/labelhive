package com.datalabel.service;

import com.datalabel.domain.AppUser;
import com.datalabel.domain.Job;
import com.datalabel.domain.Judgment;
import com.datalabel.domain.Unit;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.repository.UnitRepository;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bulk export of a job's labeled data — units with all of their judgments.
 * Used by the export endpoint and SDK clients to pull training data.
 */
@Service
public class ExportService {

    private final UnitRepository units;
    private final JudgmentRepository judgments;
    private final AppUserRepository users;
    private final JobService jobs;

    private WorkerPseudonyms pseudonyms;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPseudonyms(WorkerPseudonyms pseudonyms) { this.pseudonyms = pseudonyms; }

    public ExportService(UnitRepository units, JudgmentRepository judgments,
                         AppUserRepository users, JobService jobs) {
        this.units = units; this.judgments = judgments; this.users = users; this.jobs = jobs;
    }

    private Map<String, Object> judgmentRow(Long jobId, Judgment j, Map<Long, String> usernames, Map<Long, String> subjects, boolean identity) {
        // LinkedHashMap, not Map.of: goldCorrect/createdAt are null for non-gold judgments.
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", j.getId());
        if (identity) {
            m.put("userId", j.getUserId());
            m.put("username", usernames.getOrDefault(j.getUserId(), "user-" + j.getUserId()));
            // Same rule as the results feed: an OIDC subject, or null for a local account; never the username.
            String sub = subjects.get(j.getUserId());
            m.put("worker_oidc", sub != null);
            m.put("worker_sub", sub);
        } else {
            m.put("worker", pseudonyms.of(jobId, j.getUserId())); // same value as the results feed's "worker"
        }
        m.put("answer", j.getAnswer());
        m.put("wasGold", j.isWasGold());
        m.put("goldCorrect", j.getGoldCorrect());
        m.put("timeMs", j.getTimeMs() == null ? 0 : j.getTimeMs());
        m.put("createdAt", j.getCreatedAt() == null ? null : j.getCreatedAt().toString());
        return m;
    }

    /** Full export including worker identities (admin sessions, tokens with includeWorkerIdentity). */
    public Map<String, Object> exportJob(Long jobId) { return exportJob(jobId, true); }

    /**
     * @param includeIdentity false: no userId/username/promotedByUserId; each judgment carries the per-job
     *                        {@code worker} pseudonym instead, and units a {@code promotedBy} pseudonym.
     */
    public Map<String, Object> exportJob(Long jobId, boolean includeIdentity) {
        Job job = jobs.get(jobId);
        List<Unit> jobUnits = units.findByJobId(jobId);
        List<Judgment> all = judgments.findByJobId(jobId);

        Map<Long, String> usernames = new HashMap<>();
        Map<Long, String> subjects = new HashMap<>();
        if (includeIdentity) for (AppUser u : users.findAll()) {
            usernames.put(u.getId(), u.getUsername());
            if (u.getOidcSubject() != null) subjects.put(u.getId(), u.getOidcSubject());
        }

        Map<Long, List<Map<String, Object>>> byUnit = new HashMap<>();
        for (Judgment j : all) {
            byUnit.computeIfAbsent(j.getUnitId(), k -> new java.util.ArrayList<>()).add(judgmentRow(jobId, j, usernames, subjects, includeIdentity));
        }

        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (Unit u : jobUnits) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", u.getId());
            row.put("externalId", u.getExternalId());
            row.put("payload", u.getPayload());
            row.put("goldAnswer", u.getGoldAnswer());
            row.put("goldExplanation", u.getGoldExplanation());
            row.put("source", u.getSource());
            row.put("status", u.getStatus());
            if (includeIdentity) row.put("promotedByUserId", u.getPromotedByUserId());
            else row.put("promotedBy", u.getPromotedByUserId() == null ? null : pseudonyms.of(jobId, u.getPromotedByUserId()));
            row.put("judgments", byUnit.getOrDefault(u.getId(), List.of()));
            rows.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jobId", jobId);
        out.put("name", job.getName());
        out.put("templateType", job.getTemplateType());
        out.put("templateConfig", job.getTemplateConfig());
        out.put("units", rows);
        out.put("totalUnits", jobUnits.size());
        out.put("totalJudgments", all.size());
        return out;
    }
}
