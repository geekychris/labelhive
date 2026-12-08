package com.datalabel.service;

import com.datalabel.mail.JobMail;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

import com.datalabel.domain.*;
import com.datalabel.repository.JobRepository;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.repository.UnitRepository;
import com.datalabel.sdk.LabelingTemplate;
import com.datalabel.sdk.TemplateRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Service
public class JudgmentService {

    private final JudgmentRepository judgments;
    private final UnitRepository units;
    private final JobRepository jobs;
    private final TemplateRegistry templates;
    private final TrustService trust;
    private final GoldPromotionService promotion;

    private com.datalabel.repository.UnitSkipRepository unitSkips;

    @Autowired
    public void setUnitSkips(com.datalabel.repository.UnitSkipRepository unitSkips) { this.unitSkips = unitSkips; }

    /** Announces a finished job (JobMail emails it after commit); absent in plain unit tests. */
    private ApplicationEventPublisher events;

    @Autowired(required = false)
    public void setEvents(ApplicationEventPublisher events) { this.events = events; }

    public JudgmentService(JudgmentRepository judgments, UnitRepository units, JobRepository jobs,
                           TemplateRegistry templates, TrustService trust, GoldPromotionService promotion) {
        this.judgments = judgments; this.units = units; this.jobs = jobs;
        this.templates = templates; this.trust = trust; this.promotion = promotion;
    }

    /**
     * Records one answer. Lock order is unit row, then job row. All reads, the in-memory completion/escalation/promotion
     * decision and every unit write come first; the per-job seq bump and the judgment insert are the <em>last</em> writes
     * before commit, so the job row (the feed's ordering lock) is held only for those two statements.
     *
     * <p>A {@code {skip:true}} on a light job is not a judgment: it is recorded in {@code unit_skip} so this worker is not
     * served the unit again, and the returned {@link Judgment} is transient (no id). Skips on other jobs are
     * judgments, as before.</p>
     */
    @Transactional
    public Judgment submit(Long unitId, Long userId, JsonNode answer, Integer timeMs) {
        // Serialise answers/archives of one unit: the checks below (archived? already answered?) must see
        // the committed state. Taken before the unit is read so the read is fresh.
        units.lockForUpdate(unitId);
        Unit unit = units.findById(unitId).orElseThrow();
        Job job = jobs.findById(unit.getJobId()).orElseThrow();
        LabelingTemplate template = templates.get(job.getTemplateType());

        if (unit.getStatus() == UnitStatus.ARCHIVED) throw new IllegalStateException("unit is archived");
        boolean light = job.getGoldCadence() != null && job.getGoldCadence() == 0;
        if (light && unit.getStatus() == UnitStatus.COMPLETED && !unit.isGold())
            throw new IllegalStateException("unit already answered");

        template.validateAnswerForUnit(job.getTemplateConfig(), unit.getPayload(), answer);

        if (judgments.findByUnitIdAndUserId(unitId, userId).isPresent())
            throw new IllegalStateException("already judged");

        if (light && template.isSkip(answer)) {
            unitSkips.record(unitId, userId);
            return Judgment.builder().unitId(unitId).userId(userId).jobId(job.getId()).answer(answer).timeMs(timeMs).build();
        }

        boolean creditedThisJudgment = false;
        boolean wasGold = unit.isGold();
        Boolean goldCorrect = wasGold
                ? template.answersEqual(job.getTemplateConfig(), unit.getGoldAnswer(), answer)
                : null;

        Judgment j = Judgment.builder()
                .unitId(unitId).userId(userId).jobId(job.getId())
                .answer(answer).timeMs(timeMs)
                .wasGold(wasGold)
                .goldCorrect(goldCorrect)
                .build();

        unit.setJudgmentCount(unit.getJudgmentCount() + 1);

        if (!wasGold) {
            // Escalation: when we hit the current target but workers disagree,
            // bump the target by one (capped at maxJudgments). Workers keep
            // arriving until they reach consensus or hit the cap.
            int max = Math.max(1, job.getMaxJudgments());
            List<Judgment> all = null; // the unit's judgments including this one (not yet inserted)
            if (unit.getJudgmentCount() >= unit.getJudgmentsNeeded()
                    && unit.getJudgmentCount() < max) {
                all = new ArrayList<>(judgments.findByUnitId(unit.getId()));
                all.add(j);
                if (!allAgree(template, job.getTemplateConfig(), all)) {
                    unit.setJudgmentsNeeded(Math.min(unit.getJudgmentsNeeded() + 1, max));
                }
            }
            if (unit.getJudgmentCount() >= unit.getJudgmentsNeeded()) {
                unit.setStatus(UnitStatus.COMPLETED);
                if (job.isAutoPromoteToGold()) {
                    if (all == null) { all = new ArrayList<>(judgments.findByUnitId(unit.getId())); all.add(j); }
                    creditedThisJudgment = promotion.maybePromote(unit, job, all);
                } else {
                    promotion.maybePromote(unit, job); // returns at once for jobs that do not auto-promote
                }
            }
        }
        units.save(unit);
        units.flush();

        // Existence query, no payloads loaded; decided before the job lock is taken.
        boolean finishedJob = !wasGold && unit.getStatus() == UnitStatus.COMPLETED && events != null
                && !units.existsOpenNonGoldOtherThan(job.getId(), unit.getId());

        if (wasGold) trust.recordGoldOutcome(userId, job.getId(), goldCorrect);

        // Last writes: take the commit-ordered per-job seq (V12; locks the job row until commit) and insert.
        if (jobs.bumpJudgmentSeq(job.getId()) > 0) j.setSeq(jobs.currentJudgmentSeq(job.getId()));
        judgments.save(j);

        // Promotion ran before this judgment had an id; if it credited this answer, fill the id in (unit row, already ours).
        // Only when maybePromote credited this very judgment: a unit an admin promoted by hand, later answered by
        // that admin, must keep its own attribution.
        if (creditedThisJudgment) {
            unit.setPromotedFromJudgmentId(j.getId());
            units.save(unit);
        }
        if (finishedJob) {
            events.publishEvent(new JobMail.JobFinished(job.getId(), job.getName(), units.countByJobId(job.getId())));
        }
        return j;
    }

    private static boolean allAgree(LabelingTemplate template, JsonNode config, List<Judgment> all) {
        if (all.size() < 2) return true;
        JsonNode first = all.get(0).getAnswer();
        for (int i = 1; i < all.size(); i++) {
            if (!template.answersEqual(config, first, all.get(i).getAnswer())) return false;
        }
        return true;
    }
}
