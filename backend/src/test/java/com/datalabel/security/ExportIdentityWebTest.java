package com.datalabel.security;

import com.datalabel.controller.JobController;
import com.datalabel.controller.ReportController;
import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import com.datalabel.repository.ApiTokenRepository;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.service.*;
import com.datalabel.controller.UnitController;
import com.datalabel.domain.Unit;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.domain.AppUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** /export and the per-worker reports show real identities only to admin sessions and tokens with includeWorkerIdentity. */
@WebMvcTest(controllers = {JobController.class, ReportController.class, UnitController.class})
@Import({OidcSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class ExportIdentityWebTest {
    static final String READ = "lh_" + UUID.randomUUID();
    static final String READ_FLAGGED = "lh_" + UUID.randomUUID();
    static final String SERVICE = "lh_" + UUID.randomUUID();

    @Autowired MockMvc mvc;
    @MockitoBean ApiTokenRepository repo;
    @MockitoBean AppUserRepository users;
    @MockitoBean JobService jobs;
    @MockitoBean ExportService exporter;
    @MockitoBean AgreementService agreement;
    @MockitoBean UnitService unitService;
    @MockitoBean ResultsService results;
    @MockitoBean JudgmentRepository judgmentRepo;
    @MockitoBean WorkerPseudonyms pseudonyms;

    @BeforeEach void setup() {
        when(repo.findByTokenHash(ApiTokens.hash(READ))).thenReturn(Optional.of(
                ApiToken.builder().id(1L).name("ro").jobId(7L).build()));
        when(repo.findByTokenHash(ApiTokens.hash(READ_FLAGGED))).thenReturn(Optional.of(
                ApiToken.builder().id(2L).name("ro+id").jobId(7L).includeWorkerIdentity(true).build()));
        when(repo.findByTokenHash(ApiTokens.hash(SERVICE))).thenReturn(Optional.of(
                ApiToken.builder().id(3L).name("svc").scope(ApiTokenScope.SERVICE).build()));
        Unit u = new Unit(); u.setId(5L); u.setJobId(7L); u.setPromotedByUserId(42L);
        when(unitService.get(5L)).thenReturn(u);
        when(unitService.list(7L)).thenReturn(java.util.List.of(u));
        AppUser promoter = new AppUser(); promoter.setUsername("alice");
        when(users.findById(42L)).thenReturn(Optional.of(promoter));
        when(pseudonyms.of(7L, 42L)).thenReturn("abcd1234abcd1234");
        when(exporter.exportJob(anyLong(), anyBoolean())).thenReturn(Map.of("jobId", 7L));
        when(exporter.exportJob(anyLong())).thenReturn(Map.of("jobId", 7L));
        when(agreement.jobReport(anyLong(), anyBoolean())).thenReturn(Map.of());
        when(agreement.monitor(anyLong(), anyBoolean())).thenReturn(Map.of());
    }

    static String b(String t) { return "Bearer " + t; }

    @Test void readTokenWithoutTheFlagGetsPseudonymsInExport() throws Exception {
        mvc.perform(get("/api/jobs/7/export").header("Authorization", b(READ))).andExpect(status().isOk());
        verify(exporter).exportJob(7L, false);
        verify(exporter, never()).exportJob(7L);
    }
    @Test void readTokenWithTheFlagGetsIdentitiesInExport() throws Exception {
        mvc.perform(get("/api/jobs/7/export").header("Authorization", b(READ_FLAGGED))).andExpect(status().isOk());
        verify(exporter).exportJob(7L);
        verify(exporter, never()).exportJob(7L, false);
    }
    @Test void adminSessionIsUnchanged() throws Exception {
        mvc.perform(get("/api/jobs/7/export").with(user("root").roles("ADMIN"))).andExpect(status().isOk());
        verify(exporter).exportJob(7L);
    }
    @Test void serviceTokenIsStillDeniedExport() throws Exception {
        mvc.perform(get("/api/jobs/7/export").header("Authorization", b(SERVICE))).andExpect(status().isForbidden());
        verifyNoInteractions(exporter);
    }
    @Test void perWorkerReportsFollowTheSameRule() throws Exception {
        mvc.perform(get("/api/jobs/7/reports/monitor").header("Authorization", b(READ))).andExpect(status().isOk());
        mvc.perform(get("/api/jobs/7/reports/agreement").header("Authorization", b(READ))).andExpect(status().isOk());
        verify(agreement).monitor(7L, false);
        verify(agreement).jobReport(7L, false);
        mvc.perform(get("/api/jobs/7/reports/monitor").header("Authorization", b(READ_FLAGGED))).andExpect(status().isOk());
        verify(agreement).monitor(7L, true);
        mvc.perform(get("/api/jobs/7/reports/monitor").with(user("root").roles("ADMIN"))).andExpect(status().isOk());
        verify(agreement, times(2)).monitor(7L, true);
    }

    @Test void goldMistakesNeedTheIdentityFlag() throws Exception {
        when(agreement.goldMistakes(anyLong(), anyLong())).thenReturn(java.util.List.of());
        mvc.perform(get("/api/jobs/7/reports/worker/42/gold-mistakes").header("Authorization", b(READ))).andExpect(status().isForbidden());
        verify(agreement, never()).goldMistakes(anyLong(), anyLong());
        mvc.perform(get("/api/jobs/7/reports/worker/42/gold-mistakes").header("Authorization", b(READ_FLAGGED))).andExpect(status().isOk());
        mvc.perform(get("/api/jobs/7/reports/worker/42/gold-mistakes").with(user("root").roles("ADMIN"))).andExpect(status().isOk());
        verify(agreement, times(2)).goldMistakes(7L, 42L);
    }

    @Test void unitsHidePromoterIdentityFromTokenWithoutTheFlag() throws Exception {
        mvc.perform(get("/api/jobs/7/units/5").header("Authorization", b(READ))).andExpect(status().isOk())
                .andExpect(jsonPath("$.promotedByUserId").doesNotExist())
                .andExpect(jsonPath("$.promotedByUsername").doesNotExist())
                .andExpect(jsonPath("$.promotedBy").value("abcd1234abcd1234"));
        mvc.perform(get("/api/jobs/7/units").header("Authorization", b(READ))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].promotedByUserId").doesNotExist())
                .andExpect(jsonPath("$[0].promotedByUsername").doesNotExist())
                .andExpect(jsonPath("$[0].promotedBy").value("abcd1234abcd1234"));
    }
    @Test void unitsShowPromoterIdentityWithTheFlagAndToAdmins() throws Exception {
        mvc.perform(get("/api/jobs/7/units/5").header("Authorization", b(READ_FLAGGED))).andExpect(status().isOk())
                .andExpect(jsonPath("$.promotedByUserId").value(42))
                .andExpect(jsonPath("$.promotedByUsername").value("alice"));
        mvc.perform(get("/api/jobs/7/units").with(user("root").roles("ADMIN"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].promotedByUsername").value("alice"));
    }
}
