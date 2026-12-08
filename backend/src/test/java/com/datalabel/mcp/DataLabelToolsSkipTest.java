package com.datalabel.mcp;

import com.datalabel.domain.AppUser;
import com.datalabel.domain.Judgment;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** The MCP submitJudgment tool must not 500 on a light-job skip (no judgment id). */
class DataLabelToolsSkipTest {
    final ObjectMapper m = new ObjectMapper();
    JudgmentService judgments = mock(JudgmentService.class);
    AppUserRepository users = mock(AppUserRepository.class);
    DataLabelTools tools;

    @BeforeEach void setup() {
        tools = new DataLabelTools(mock(JobService.class), mock(UnitService.class), mock(TaskFeedService.class), judgments,
                mock(AgreementService.class), mock(ExportService.class), null, users, mock(ResultsService.class));
        AppUser u = new AppUser(); u.setId(7L); u.setUsername("ann");
        when(users.findByUsername("ann")).thenReturn(Optional.of(u));
    }

    @Test void aLightJobSkipReturnsOkSkippedWithoutAnException() throws Exception {
        Judgment transientSkip = Judgment.builder().unitId(1L).userId(7L).answer(m.readTree("{\"skip\":true}")).build();
        when(judgments.submit(any(), any(), any(), any())).thenReturn(transientSkip);
        Map<String, Object> out = tools.submitJudgment(1L, "ann", m.readTree("{\"skip\":true}"), 5);
        assertThat(out).containsEntry("ok", true).containsEntry("skipped", true).doesNotContainKey("judgmentId");
    }

    @Test void aNormalAnswerReturnsTheJudgmentId() throws Exception {
        Judgment saved = Judgment.builder().id(99L).unitId(1L).userId(7L).answer(m.readTree("{}")).build();
        when(judgments.submit(any(), any(), any(), any())).thenReturn(saved);
        assertThat(tools.submitJudgment(1L, "ann", m.readTree("{}"), 5)).containsEntry("ok", true).containsEntry("judgmentId", 99L);
    }
}
