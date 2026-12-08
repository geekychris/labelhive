package com.datalabel.service;

import com.datalabel.domain.AppUser;
import com.datalabel.domain.Judgment;
import com.datalabel.domain.Unit;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.repository.JobRepository;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.repository.UnitRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Incremental judgments for external callers: {@code GET /api/jobs/{id}/results?since=<cursor>&limit=N}.
 * The cursor is the judgment's per-job commit-ordered {@code seq} (V12), so paging with the returned
 * {@code next_cursor} yields every judgment exactly once even while workers are answering.
 */
@Service
public class JudgmentFeedService {
    static final int DEFAULT_LIMIT = 500;
    static final int MAX_LIMIT = 2000;

    private final JobRepository jobs;
    private final JudgmentRepository judgments;
    private final UnitRepository units;
    private final AppUserRepository users;

    public JudgmentFeedService(JobRepository jobs, JudgmentRepository judgments, UnitRepository units, AppUserRepository users) {
        this.jobs = jobs; this.judgments = judgments; this.units = units; this.users = users;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> feed(Long jobId, String since, Integer limit) {
        jobs.findById(jobId).orElseThrow(() -> new NoSuchElementException("no job " + jobId));
        long after = parse(since);
        int size = limit == null || limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);

        List<Judgment> page = judgments.findByJobIdAndSeqGreaterThanOrderBySeqAsc(jobId, after, PageRequest.of(0, size));
        Map<Long, Unit> unitById = units.findAllById(page.stream().map(Judgment::getUnitId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Unit::getId, u -> u));
        Map<Long, AppUser> userById = users.findAllById(page.stream().map(Judgment::getUserId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(AppUser::getId, u -> u));

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Judgment j : page) {
            Unit u = unitById.get(j.getUnitId());
            AppUser w = userById.get(j.getUserId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("cursor", String.valueOf(j.getSeq()));
            m.put("judgment_id", j.getId());
            m.put("unit_id", j.getUnitId());
            m.put("external_id", u == null ? null : u.getExternalId());
            m.put("answer", j.getAnswer());
            m.put("worker_sub", w == null ? null : (w.getOidcSubject() != null ? w.getOidcSubject() : w.getUsername()));
            m.put("worker_username", w == null ? null : w.getUsername());
            m.put("was_gold", j.isWasGold());
            m.put("created_at", j.getCreatedAt());
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("job_id", jobId);
        out.put("judgments", rows);
        out.put("next_cursor", page.isEmpty() ? String.valueOf(after) : String.valueOf(page.get(page.size() - 1).getSeq()));
        return out;
    }

    static long parse(String since) {
        if (since == null || since.isBlank()) return 0;
        try {
            long v = Long.parseLong(since.trim());
            if (v < 0) throw new NumberFormatException();
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid cursor '" + since + "'; use the next_cursor of a previous page, or empty");
        }
    }
}
