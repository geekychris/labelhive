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

import java.util.List;

@Service
public class JudgmentService {

    private final JudgmentRepository judgments;
    private final UnitRepository units;
    private final JobRepository jobs;
    private final TemplateRegistry templates;
    private final TrustService trust;
    private final GoldPromotionService promotion;

    /** Announces a finished job (JobMail emails it after commit); absent in plain unit tests. */
    private ApplicationEventPublisher events;

    @Autowired(required = false)
    public void setEvents(ApplicationEventPublisher events) { this.events = events; }

    public JudgmentService(JudgmentRepository judgments, UnitRepository units, JobRepository jobs,
                           TemplateRegistry templates, TrustService trust, GoldPromotionService promotion) {
        this.judgments = judgments; this.units = units; this.jobs = jobs;
        this.templates = templates; this.trust = trust; this.promotion = promotion;
    }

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

        boolean wasGold = unit.isGold();
        Boolean goldCorrect = wasGold
                ? template.answersEqual(job.getTemplateConfig(), unit.getGoldAnswer(), answer)
                : null;

        // Commit-ordered per-job sequence (see V12); holds the job row lock until this transaction commits.
        Long seq = null;
        if (jobs.bumpJudgmentSeq(job.getId()) > 0) seq = jobs.currentJudgmentSeq(job.getId());

        Judgment j = Judgment.builder()
                .unitId(unitId).userId(userId)
                .jobId(job.getId()).seq(seq)
                .answer(answer).timeMs(timeMs)
                .wasGold(wasGold)
                .goldCorrect(goldCorrect)
                .build();
        judgments.save(j);

        unit.setJudgmentCount(unit.getJudgmentCount() + 1);

        if (!wasGold) {
            // Escalation: when we hit the current target but workers disagree,
            // bump the target by one (capped at maxJudgments). Workers keep
            // arriving until they reach consensus or hit the cap.
            int max = Math.max(1, job.getMaxJudgments());
            if (unit.getJudgmentCount() >= unit.getJudgmentsNeeded()
                    && unit.getJudgmentCount() < max) {
                List<Judgment> all = judgments.findByUnitId(unit.getId());
                if (!allAgree(template, job.getTemplateConfig(), all)) {
                    unit.setJudgmentsNeeded(Math.min(unit.getJudgmentsNeeded() + 1, max));
                }
            }
            if (unit.getJudgmentCount() >= unit.getJudgmentsNeeded()) {
                unit.setStatus(UnitStatus.COMPLETED);
                promotion.maybePromote(unit, job);
            }
        }
        units.save(unit);
        if (!wasGold && unit.getStatus() == UnitStatus.COMPLETED && events != null) {
            boolean anyOpen = units.findByJobIdAndStatus(job.getId(), UnitStatus.OPEN).stream()
                    .anyMatch(u -> !u.isGold() && !u.getId().equals(unit.getId()));
            if (!anyOpen) {
                events.publishEvent(new JobMail.JobFinished(job.getId(), job.getName(), units.countByJobId(job.getId())));
            }
        }

        if (wasGold) trust.recordGoldOutcome(userId, job.getId(), goldCorrect);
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
