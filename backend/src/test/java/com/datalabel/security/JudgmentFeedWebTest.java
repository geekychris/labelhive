package com.datalabel.security;

import com.datalabel.controller.JobController;
import com.datalabel.controller.JudgmentFeedController;
import com.datalabel.controller.UnitController;
import com.datalabel.domain.*;
import com.datalabel.repository.*;
import com.datalabel.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Token access to {@code /results?since=} and {@code /units/archive}. */
@WebMvcTest(controllers = {JobController.class, UnitController.class, JudgmentFeedController.class})
@Import({OidcSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class JudgmentFeedWebTest {
    static final String SVC = "lh_" + UUID.randomUUID();
    static final String READ = "lh_" + UUID.randomUUID();

    @Autowired MockMvc mvc;
    @MockitoBean com.datalabel.service.WorkerPseudonyms workerPseudonyms;
    @MockitoBean ApiTokenRepository repo;
    @MockitoBean AppUserRepository users;
    @MockitoBean JobRepository jobRepo;
    @MockitoBean JudgmentRepository judgments;
    @MockitoBean JobService jobs;
    @MockitoBean ExportService exporter;
    @MockitoBean UnitService units;
    @MockitoBean ResultsService results;
    @MockitoBean JudgmentFeedService feed;

    @BeforeEach void setup() {
        when(repo.findByTokenHash(ApiTokens.hash(SVC))).thenReturn(Optional.of(
                ApiToken.builder().id(1L).name("faces").scope(ApiTokenScope.SERVICE).build()));
        when(repo.findByTokenHash(ApiTokens.hash(READ))).thenReturn(Optional.of(
                ApiToken.builder().id(2L).name("ro").jobId(7L).build()));
        Job mine = new Job(); mine.setId(7L); mine.setCreatedByTokenId(1L);
        Job theirs = new Job(); theirs.setId(8L); theirs.setCreatedByTokenId(55L);
        when(jobRepo.findById(7L)).thenReturn(Optional.of(mine));
        when(jobRepo.findById(8L)).thenReturn(Optional.of(theirs));
        when(feed.feed(any(), any(), any(), anyBoolean())).thenReturn(Map.of("judgments", java.util.List.of(), "next_cursor", "0"));
        when(results.results(any(), any(), any())).thenReturn(Map.of("items", java.util.List.of()));
        when(units.archiveByExternalIds(any(), any())).thenReturn(Map.of("archived", 1));
    }

    static String b(String t) { return "Bearer " + t; }

    @Test void readOnlyTokenPagesItsOwnJobsFeed() throws Exception {
        mvc.perform(get("/api/jobs/7/results?since=&limit=10").header("Authorization", b(READ)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.next_cursor").value("0"));
        verify(feed).feed(7L, "", 10, false);
        verifyNoInteractions(results);
    }
    @Test void withoutSinceTheConsensusReportIsServedAsBefore() throws Exception {
        mvc.perform(get("/api/jobs/7/results").header("Authorization", b(READ))).andExpect(status().isOk());
        verify(results).results(7L, null, null);
        verifyNoInteractions(feed);
    }
    @Test void readOnlyTokenCannotUseAnotherJobOrArchive() throws Exception {
        mvc.perform(get("/api/jobs/8/results?since=1").header("Authorization", b(READ))).andExpect(status().isForbidden());
        mvc.perform(post("/api/jobs/7/units/archive").header("Authorization", b(READ))
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalIds\":[\"a\"]}")).andExpect(status().isForbidden());
        verifyNoInteractions(units);
    }
    @Test void serviceTokenFeedsAndArchivesItsOwnJobOnly() throws Exception {
        mvc.perform(get("/api/jobs/7/results?since=3").header("Authorization", b(SVC))).andExpect(status().isOk());
        mvc.perform(post("/api/jobs/7/units/archive").header("Authorization", b(SVC))
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalIds\":[\"a\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.archived").value(1));
        mvc.perform(get("/api/jobs/8/results?since=3").header("Authorization", b(SVC))).andExpect(status().isForbidden());
        mvc.perform(post("/api/jobs/8/units/archive").header("Authorization", b(SVC))
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalIds\":[]}")).andExpect(status().isForbidden());
        verify(units, times(1)).archiveByExternalIds(any(), any());
    }
}
