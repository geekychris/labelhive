package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.JobRepository;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.repository.UnitRepository;
import com.datalabel.sdk.TemplateRegistry;
import com.datalabel.template.types.FreeTextTemplate;
import com.datalabel.template.types.MultipleChoiceTemplate;
import com.datalabel.template.types.SpanAnnotationTemplate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Map-backed Job/Unit/Judgment repositories (Mockito) so service tests run without a database. */
class InMemoryRepos {
    final ObjectMapper m = new ObjectMapper();
    final Map<Long, Job> jobs = new LinkedHashMap<>();
    final Map<Long, Unit> units = new LinkedHashMap<>();
    final List<Judgment> judgments = new ArrayList<>();
    final AtomicLong ids = new AtomicLong(100);
    final JobRepository jobRepo = mock(JobRepository.class);
    final UnitRepository unitRepo = mock(UnitRepository.class);
    final JudgmentRepository judgmentRepo = mock(JudgmentRepository.class);
    final TemplateRegistry templates = new TemplateRegistry(
            List.of(new MultipleChoiceTemplate(), new FreeTextTemplate(), new SpanAnnotationTemplate()));

    InMemoryRepos() {
        when(jobRepo.save(any(Job.class))).thenAnswer(i -> { Job j = i.getArgument(0);
            if (j.getId() == null) j.setId(ids.incrementAndGet()); jobs.put(j.getId(), j); return j; });
        when(jobRepo.findById(any(Long.class))).thenAnswer(i -> Optional.ofNullable(jobs.get(i.<Long>getArgument(0))));
        when(unitRepo.save(any(Unit.class))).thenAnswer(i -> { Unit u = i.getArgument(0);
            if (u.getId() == null) u.setId(ids.incrementAndGet()); units.put(u.getId(), u); return u; });
        when(unitRepo.findByJobId(any(Long.class))).thenAnswer(i ->
                units.values().stream().filter(u -> u.getJobId().equals(i.<Long>getArgument(0))).toList());
        when(unitRepo.findByJobIdAndExternalIdIn(any(Long.class), any())).thenAnswer(i -> {
            Collection<String> want = i.getArgument(1);
            return units.values().stream().filter(u -> u.getJobId().equals(i.<Long>getArgument(0))
                    && want.contains(u.getExternalId())).toList(); });
        when(judgmentRepo.findByJobId(any(Long.class))).thenAnswer(i -> {
            Set<Long> in = new HashSet<>();
            units.values().stream().filter(u -> u.getJobId().equals(i.<Long>getArgument(0))).forEach(u -> in.add(u.getId()));
            return judgments.stream().filter(j -> in.contains(j.getUnitId())).toList(); });
    }

    JsonNode j(String s) { try { return m.readTree(s); } catch (Exception e) { throw new RuntimeException(e); } }

    JobService jobService() { return new JobService(jobRepo, unitRepo, templates); }
    UnitService unitService() { return new UnitService(unitRepo, jobRepo, templates, m); }
    ResultsService resultsService() { return new ResultsService(jobRepo, unitRepo, judgmentRepo, templates); }

    Job newJob(String type, String config, int min) {
        Job job = new Job();
        job.setName("j"); job.setTemplateType(type); job.setTemplateConfig(j(config)); job.setMinJudgments(min);
        return jobService().create(job);
    }

    /** Records a judgment and keeps the unit's counters like JudgmentService does. */
    void judge(Unit u, long user, String answer, Boolean goldCorrect) {
        Judgment x = new Judgment(); x.setId(ids.incrementAndGet()); x.setUnitId(u.getId()); x.setUserId(user);
        x.setAnswer(j(answer)); x.setWasGold(u.isGold()); x.setGoldCorrect(goldCorrect);
        judgments.add(x);
        u.setJudgmentCount(u.getJudgmentCount() + 1);
        if (u.getJudgmentCount() >= u.getJudgmentsNeeded()) u.setStatus(UnitStatus.COMPLETED);
    }
}
