package com.datalabel.service;

import com.datalabel.domain.*;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.repository.UnitRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ExportServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void exportJobIncludesJudgmentsOnNonGoldUnits() throws Exception {
        UnitRepository units = mock(UnitRepository.class);
        JudgmentRepository judgments = mock(JudgmentRepository.class);
        AppUserRepository users = mock(AppUserRepository.class);
        JobService jobs = mock(JobService.class);

        Job job = new Job();
        job.setId(1L);
        job.setName("j");
        when(jobs.get(1L)).thenReturn(job);

        Unit gold = new Unit(); gold.setId(10L); gold.setJobId(1L);
        Unit plain = new Unit(); plain.setId(11L); plain.setJobId(1L);
        when(units.findByJobId(1L)).thenReturn(List.of(gold, plain));

        ObjectMapper m = new ObjectMapper();
        Judgment g = new Judgment(); g.setId(1L); g.setUnitId(10L); g.setUserId(5L);
        g.setAnswer(m.readTree("{\"choice\":\"a\"}")); g.setWasGold(true); g.setGoldCorrect(true);
        // non-gold judgment: goldCorrect stays null
        Judgment n = new Judgment(); n.setId(2L); n.setUnitId(11L); n.setUserId(5L);
        n.setAnswer(m.readTree("{\"choice\":\"b\"}")); n.setWasGold(false);
        when(judgments.findByJobId(1L)).thenReturn(List.of(g, n));
        when(users.findAll()).thenReturn(List.of());

        Map<String, Object> out = new ExportService(units, judgments, users, jobs).exportJob(1L);

        assertThat(out.get("totalJudgments")).isEqualTo(2);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("units");
        assertThat(((List<?>) rows.get(0).get("judgments"))).hasSize(1);
        assertThat(((List<?>) rows.get(1).get("judgments"))).hasSize(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void exportWithoutIdentityCarriesPseudonymsThatMatchTheFeed() throws Exception {
        UnitRepository units = mock(UnitRepository.class);
        JudgmentRepository judgments = mock(JudgmentRepository.class);
        AppUserRepository users = mock(AppUserRepository.class);
        JobService jobs = mock(JobService.class);
        for (long id : new long[]{1L, 2L}) { Job job = new Job(); job.setId(id); job.setName("j" + id); when(jobs.get(id)).thenReturn(job); }
        Unit u1 = new Unit(); u1.setId(10L); u1.setJobId(1L); u1.setPromotedByUserId(5L);
        Unit u2 = new Unit(); u2.setId(20L); u2.setJobId(2L);
        when(units.findByJobId(1L)).thenReturn(List.of(u1));
        when(units.findByJobId(2L)).thenReturn(List.of(u2));
        ObjectMapper m = new ObjectMapper();
        Judgment a = new Judgment(); a.setId(1L); a.setUnitId(10L); a.setUserId(5L); a.setAnswer(m.readTree("{}"));
        Judgment b = new Judgment(); b.setId(2L); b.setUnitId(20L); b.setUserId(5L); b.setAnswer(m.readTree("{}"));
        when(judgments.findByJobId(1L)).thenReturn(List.of(a));
        when(judgments.findByJobId(2L)).thenReturn(List.of(b));
        AppUser ann = new AppUser(); ann.setId(5L); ann.setUsername("ann");
        when(users.findAll()).thenReturn(List.of(ann));
        WorkerPseudonyms pseudo = new WorkerPseudonyms("test-secret", null);
        ExportService svc = new ExportService(units, judgments, users, jobs);
        svc.setPseudonyms(pseudo);

        Map<String, Object> out1 = svc.exportJob(1L, false);
        Map<String, Object> out2 = svc.exportJob(2L, false);

        Map<String, Object> row1 = (Map<String, Object>) ((List<?>) out1.get("units")).get(0);
        Map<String, Object> j1 = (Map<String, Object>) ((List<?>) row1.get("judgments")).get(0);
        Map<String, Object> j2 = (Map<String, Object>) ((List<?>) ((Map<String, Object>) ((List<?>) out2.get("units")).get(0)).get("judgments")).get(0);
        assertThat(j1).doesNotContainKeys("userId", "username");
        assertThat(row1).doesNotContainKey("promotedByUserId");
        assertThat(j1.get("worker")).isEqualTo(WorkerPseudonyms.pseudonym("test-secret".getBytes(), 1L, 5L)).isEqualTo(row1.get("promotedBy"));
        assertThat(j2.get("worker")).isNotEqualTo(j1.get("worker"));   // same worker, other job
        verifyNoInteractions(users);                                    // no identity lookup at all

        Map<String, Object> full = svc.exportJob(1L);
        Map<String, Object> fj = (Map<String, Object>) ((List<?>) ((Map<String, Object>) ((List<?>) full.get("units")).get(0)).get("judgments")).get(0);
        assertThat(fj).containsEntry("userId", 5L).containsEntry("username", "ann").doesNotContainKey("worker");
        assertThat(fj).containsEntry("worker_oidc", false).containsEntry("worker_sub", null);   // local account: no sub
        assertThat(j1).doesNotContainKeys("worker_oidc", "worker_sub");                           // pseudonymised: unchanged
        ann.setOidcSubject("sub-ann");
        Map<String, Object> oidc = svc.exportJob(1L);
        Map<String, Object> oj = (Map<String, Object>) ((List<?>) ((Map<String, Object>) ((List<?>) oidc.get("units")).get(0)).get("judgments")).get(0);
        assertThat(oj).containsEntry("worker_oidc", true).containsEntry("worker_sub", "sub-ann").containsEntry("username", "ann");
    }
}
