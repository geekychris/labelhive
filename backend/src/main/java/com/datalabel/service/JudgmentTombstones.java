package com.datalabel.service;

import com.datalabel.domain.Judgment;
import com.datalabel.domain.JudgmentTombstone;
import com.datalabel.repository.JobRepository;
import com.datalabel.repository.JudgmentTombstoneRepository;
import com.datalabel.repository.UnitRepository;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Tells results-feed readers that a judgment they may have seen is gone. Call it as the <em>last</em> writes of the
 * deleting transaction (after the unit saves, so the lock order stays unit then job): each tombstone takes the next
 * seq of the same per-job counter as live judgments, so it lands in the feed in commit order.
 * A judgment without a seq was never in the feed and gets no tombstone.
 */
@Component
public class JudgmentTombstones {
    private final JobRepository jobs;
    private final UnitRepository units;
    private final JudgmentTombstoneRepository repo;

    public JudgmentTombstones(JobRepository jobs, UnitRepository units, JudgmentTombstoneRepository repo) {
        this.jobs = jobs; this.units = units; this.repo = repo;
    }

    public void record(Long jobId, List<Judgment> deleted) {
        for (Judgment j : deleted) {
            if (j.getSeq() == null) continue;
            if (jobs.bumpJudgmentSeq(jobId) == 0) continue;
            Long seq = jobs.currentJudgmentSeq(jobId);
            String ext = units.findById(j.getUnitId()).map(u -> u.getExternalId()).orElse(null);
            repo.save(JudgmentTombstone.builder().jobId(jobId).seq(seq).judgmentId(j.getId())
                    .unitId(j.getUnitId()).externalId(ext).build());
        }
    }
}
