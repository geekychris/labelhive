package com.datalabel.service;

import com.datalabel.domain.AppUser;
import com.datalabel.domain.Judgment;
import com.datalabel.domain.JudgmentTombstone;
import com.datalabel.domain.Unit;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.repository.JobRepository;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.repository.JudgmentTombstoneRepository;
import com.datalabel.repository.UnitRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Incremental judgments for external callers: {@code GET /api/jobs/{id}/results?since=<cursor>&limit=N}.
 * The cursor is the judgment's per-job commit-ordered {@code seq} (V12), so paging with the returned
 * {@code next_cursor} yields every judgment exactly once even while workers are answering. Deleted judgments appear
 * as tombstone rows ({@code deleted:true}) at their own seq. Worker identity is opt-in (see {@code docs/AUTH.md}).
 */
@Service
public class JudgmentFeedService {
    static final int DEFAULT_LIMIT = 500;
    static final int MAX_LIMIT = 2000;

    private final JobRepository jobs;
    private final JudgmentRepository judgments;
    private final UnitRepository units;
    private final AppUserRepository users;
    private final JudgmentTombstoneRepository tombstones;
    private final WorkerPseudonyms pseudonyms;

    public JudgmentFeedService(JobRepository jobs, JudgmentRepository judgments, UnitRepository units, AppUserRepository users,
                               JudgmentTombstoneRepository tombstones, WorkerPseudonyms pseudonyms) {
        this.jobs = jobs; this.judgments = judgments; this.units = units; this.users = users;
        this.tombstones = tombstones; this.pseudonyms = pseudonyms;
    }

    /** The feed without real worker identities: each row has only the per-job {@code worker} pseudonym. */
    public Map<String, Object> feed(Long jobId, String since, Integer limit) { return feed(jobId, since, limit, false); }

    /**
     * @param includeIdentity add {@code worker_sub} / {@code worker_username}. Only for admin sessions and tokens
     *                        created with {@code includeWorkerIdentity=true}; the caller decides.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> feed(Long jobId, String since, Integer limit, boolean includeIdentity) {
        jobs.findById(jobId).orElseThrow(() -> new NoSuchElementException("no job " + jobId));
        long after = parse(since);
        Long current = jobs.currentJudgmentSeq(jobId);
        if (current != null && after > current)
            throw new IllegalArgumentException("cursor '" + since + "' does not belong to this job (it is ahead of the job's last result)");
        int size = limit == null || limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);

        // Judgments and tombstones share one per-job counter: merge by seq and cut at `size`.
        // Under READ COMMITTED each query has its own snapshot. Both are bounded by `current` (read above) so that a
        // judgment committing between the two reads cannot be skipped while a later tombstone is seen: every seq up to
        // the committed counter has committed (each bump holds the job row until commit), nothing above it is read.
        long upTo = current == null ? 0 : current;
        List<Judgment> js = judgments.findByJobIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(jobId, after, upTo, PageRequest.of(0, size));
        List<JudgmentTombstone> ts = tombstones.findByJobIdAndSeqGreaterThanAndSeqLessThanEqualOrderBySeqAsc(jobId, after, upTo, PageRequest.of(0, size));
        List<Object> page = new ArrayList<>(js.size() + ts.size());
        int a = 0, b = 0;
        while (page.size() < size && (a < js.size() || b < ts.size())) {
            if (b >= ts.size() || (a < js.size() && js.get(a).getSeq() < ts.get(b).getSeq())) page.add(js.get(a++));
            else page.add(ts.get(b++));
        }

        Map<Long, Unit> unitById = units.findAllById(js.stream().map(Judgment::getUnitId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Unit::getId, u -> u));
        Map<Long, AppUser> userById = includeIdentity
                ? users.findAllById(js.stream().map(Judgment::getUserId).collect(Collectors.toSet()))
                        .stream().collect(Collectors.toMap(AppUser::getId, u -> u))
                : Map.of();

        List<Map<String, Object>> rows = new ArrayList<>();
        long last = after;
        for (Object o : page) {
            Map<String, Object> m = new LinkedHashMap<>();
            if (o instanceof JudgmentTombstone t) {
                m.put("cursor", String.valueOf(t.getSeq()));
                m.put("deleted", true);
                m.put("judgment_id", t.getJudgmentId());
                m.put("unit_id", t.getUnitId());
                m.put("external_id", t.getExternalId());
                m.put("created_at", t.getCreatedAt());
                last = t.getSeq();
            } else {
                Judgment j = (Judgment) o;
                Unit u = unitById.get(j.getUnitId());
                m.put("cursor", String.valueOf(j.getSeq()));
                m.put("judgment_id", j.getId());
                m.put("unit_id", j.getUnitId());
                m.put("external_id", u == null ? null : u.getExternalId());
                m.put("answer", j.getAnswer());
                m.put("worker", pseudonyms.of(jobId, j.getUserId()));
                if (includeIdentity) {
                    AppUser w = userById.get(j.getUserId());
                    // worker_sub is an identity-provider subject or null, never a username (a local account may be named
                    // like someone else's subject); worker_oidc says which.
                    String sub = w == null ? null : w.getOidcSubject();
                    m.put("worker_oidc", sub != null);
                    m.put("worker_sub", sub);
                    m.put("worker_username", w == null ? null : w.getUsername());
                }
                m.put("was_gold", j.isWasGold());
                m.put("created_at", j.getCreatedAt());
                last = j.getSeq();
            }
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("job_id", jobId);
        out.put("judgments", rows);
        out.put("next_cursor", String.valueOf(last));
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
