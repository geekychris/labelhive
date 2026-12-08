package com.datalabel.security;

import com.datalabel.controller.JobController;
import com.datalabel.controller.ReportController;
import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import com.datalabel.repository.ApiTokenRepository;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.service.*;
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
@WebMvcTest(controllers = {JobController.class, ReportController.class})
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

    @BeforeEach void setup() {
        when(repo.findByTokenHash(ApiTokens.hash(READ))).thenReturn(Optional.of(
                ApiToken.builder().id(1L).name("ro").jobId(7L).build()));
        when(repo.findByTokenHash(ApiTokens.hash(READ_FLAGGED))).thenReturn(Optional.of(
                ApiToken.builder().id(2L).name("ro+id").jobId(7L).includeWorkerIdentity(true).build()));
        when(repo.findByTokenHash(ApiTokens.hash(SERVICE))).thenReturn(Optional.of(
                ApiToken.builder().id(3L).name("svc").scope(ApiTokenScope.SERVICE).build()));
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
}
