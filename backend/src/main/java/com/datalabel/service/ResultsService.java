package com.datalabel.service;

import com.datalabel.domain.Job;
import com.datalabel.domain.Judgment;
import com.datalabel.domain.Unit;
import com.datalabel.domain.UnitStatus;
import com.datalabel.repository.JobRepository;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.repository.UnitRepository;
import com.datalabel.sdk.LabelingTemplate;
import com.datalabel.sdk.TemplateRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * The results a caller needs to use a finished (or running) job: per item the consensus label, agreement and gold
 * outcome, plus job-level progress and gold accuracy. Unlike {@code /export} it carries no worker identity
 * (no user ids, no usernames) and no individual answers.
 */
@Service
public class ResultsService {
    static final int DEFAULT_LIMIT = 500;
    static final int MAX_LIMIT = 2000;

    private final JobRepository jobs;
    private final UnitRepository units;
    private final JudgmentRepository judgments;
    private final TemplateRegistry templates;

    public ResultsService(JobRepository jobs, UnitRepository units, JudgmentRepository judgments, TemplateRegistry templates) {
        this.jobs = jobs; this.units = units; this.judgments = judgments; this.templates = templates;
    }

    public Map<String, Object> results(Long jobId, Long after, Integer limit) {
        Job job = jobs.findById(jobId).orElseThrow(() -> new NoSuchElementException("no job " + jobId));
        LabelingTemplate template = templates.get(job.getTemplateType());
        int pageSize = limit == null || limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);

        List<Unit> all = new ArrayList<>(units.findByJobId(jobId));
        all.sort(Comparator.comparing(Unit::getId));
        Map<Long, List<Judgment>> byUnit = new HashMap<>();
        for (Judgment j : judgments.findByJobId(jobId)) byUnit.computeIfAbsent(j.getUnitId(), k -> new ArrayList<>()).add(j);

        long goldUnits = 0, completed = 0, nonGold = 0, nonGoldCompleted = 0, judgmentCount = 0;
        long goldAttempts = 0, goldRight = 0;
        double agreementSum = 0; int agreementItems = 0;
        Map<Long, Double> agreementByUnit = new HashMap<>();
        for (Unit u : all) {
            List<Judgment> js = byUnit.getOrDefault(u.getId(), List.of());
            judgmentCount += js.size();
            if (u.isGold()) {
                goldUnits++;
                for (Judgment j : js) if (j.getGoldCorrect() != null) { goldAttempts++; if (j.getGoldCorrect()) goldRight++; }
            } else {
                nonGold++;
                if (u.getStatus() == UnitStatus.COMPLETED) nonGoldCompleted++;
            }
            if (u.getStatus() == UnitStatus.COMPLETED) completed++;
            Double a = agreement(template, job, js);
            if (a != null) {
                agreementByUnit.put(u.getId(), a);
                if (!u.isGold()) { agreementSum += a; agreementItems++; }
            }
        }

        List<Map<String, Object>> items = new ArrayList<>();
        Long next = null;
        for (Unit u : all) {
            if (after != null && u.getId() <= after) continue;
            if (items.size() == pageSize) { next = items.isEmpty() ? null : (Long) items.get(items.size() - 1).get("unitId"); break; }
            List<Judgment> js = byUnit.getOrDefault(u.getId(), List.of());
            List<JsonNode> answers = js.stream().map(Judgment::getAnswer).filter(Objects::nonNull).toList();
            JsonNode consensus = answers.isEmpty() ? null : template.aggregate(job.getTemplateConfig(), answers);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("unitId", u.getId());
            m.put("externalId", u.getExternalId());
            m.put("status", u.getStatus());
            m.put("judgmentCount", js.size());
            m.put("consensus", consensus);
            m.put("agreement", agreementByUnit.get(u.getId()));
            m.put("gold", u.isGold());
            m.put("goldCorrect", u.isGold() && consensus != null
                    ? template.answersEqual(job.getTemplateConfig(), u.getGoldAnswer(), consensus) : null);
            items.add(m);
        }

        Map<String, Object> progress = new LinkedHashMap<>();
        progress.put("totalUnits", all.size());
        progress.put("completedUnits", completed);
        progress.put("goldUnits", goldUnits);
        progress.put("nonGoldUnits", nonGold);
        progress.put("completedNonGoldUnits", nonGoldCompleted);
        progress.put("judgments", judgmentCount);
        // Units that someone skipped and nobody judged (not archived): every eligible worker may have skipped them, so they
        // stay open with no signal otherwise. A count only; callers re-queue or resolve them elsewhere.
        progress.put("skippedNoJudgment", units.countSkippedWithoutJudgment(jobId));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("meanAgreement", agreementItems == 0 ? null : round(agreementSum / agreementItems));
        summary.put("goldAttempts", goldAttempts);
        summary.put("goldAccuracy", goldAttempts == 0 ? null : round((double) goldRight / goldAttempts));
        summary.put("completed", nonGold > 0 && nonGoldCompleted == nonGold);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jobId", jobId);
        out.put("status", job.getStatus());
        out.put("templateType", job.getTemplateType());
        out.put("progress", progress);
        out.put("summary", summary);
        out.put("items", items);
        out.put("nextCursor", next);
        return out;
    }

    /** Mean pairwise agreement of a unit's (non-gold-attempt) judgments; null when fewer than two. */
    private static Double agreement(LabelingTemplate t, Job job, List<Judgment> js) {
        if (js.size() < 2) return null;
        double s = 0; int p = 0;
        for (int i = 0; i < js.size(); i++)
            for (int k = i + 1; k < js.size(); k++) {
                s += t.agreementScore(job.getTemplateConfig(), js.get(i).getAnswer(), js.get(k).getAnswer());
                p++;
            }
        return round(s / p);
    }

    private static double round(double v) { return Math.round(v * 1000.0) / 1000.0; }
}
