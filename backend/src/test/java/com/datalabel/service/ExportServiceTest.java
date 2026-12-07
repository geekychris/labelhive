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
}
