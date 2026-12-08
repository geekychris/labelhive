package com.datalabel.security;

import com.datalabel.controller.JobController;
import com.datalabel.domain.ApiToken;
import com.datalabel.repository.ApiTokenRepository;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.service.ExportService;
import com.datalabel.service.JobService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Bearer API tokens outside the debug profile: valid, invalid, revoked, wrong job, write attempts. */
@WebMvcTest(controllers = JobController.class)
@Import({OidcSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class ApiTokenWebTest {

    static final String GOOD = "lh_" + java.util.UUID.randomUUID();
    static final String REVOKED = "lh_" + java.util.UUID.randomUUID();

    @Autowired MockMvc mvc;
    @MockitoBean ApiTokenRepository repo;
    @MockitoBean AppUserRepository users;
    @MockitoBean JobService jobs;
    @MockitoBean ExportService exporter;
    @MockitoBean com.datalabel.service.UnitService unitService;
    @MockitoBean com.datalabel.service.ResultsService results;

    @BeforeEach void setup() {
        when(repo.findByTokenHash(ApiTokens.hash(GOOD))).thenReturn(Optional.of(
                ApiToken.builder().id(1L).name("ds").jobId(7L).tokenHash(ApiTokens.hash(GOOD)).build()));
        when(repo.findByTokenHash(ApiTokens.hash(REVOKED))).thenReturn(Optional.of(
                ApiToken.builder().id(2L).name("old").jobId(7L).revokedAt(Instant.now()).build()));
        when(exporter.exportJob(7L)).thenReturn(Map.of("jobId", 7L));
        when(exporter.exportJob(7L, false)).thenReturn(Map.of("jobId", 7L)); // token without includeWorkerIdentity
    }

    @Test void validTokenExportsItsJob() throws Exception {
        mvc.perform(get("/api/jobs/7/export").header("Authorization", "Bearer " + GOOD))
                .andExpect(status().isOk()).andExpect(jsonPath("$.jobId").value(7));
    }

    @Test void unknownTokenIs401() throws Exception {
        mvc.perform(get("/api/jobs/7/export").header("Authorization", "Bearer lh_nope"))
                .andExpect(status().isUnauthorized());
    }

    @Test void revokedTokenIs401() throws Exception {
        mvc.perform(get("/api/jobs/7/export").header("Authorization", "Bearer " + REVOKED))
                .andExpect(status().isUnauthorized());
    }

    @Test void noCredentialsIs401() throws Exception {
        mvc.perform(get("/api/jobs/7/export")).andExpect(status().isUnauthorized());
    }

    @Test void tokenCannotReachAnotherJobOrTheJobList() throws Exception {
        mvc.perform(get("/api/jobs/8/export").header("Authorization", "Bearer " + GOOD)).andExpect(status().isForbidden());
        mvc.perform(get("/api/jobs").header("Authorization", "Bearer " + GOOD)).andExpect(status().isForbidden());
    }

    @Test void tokenIsReadOnlyAndCannotManageTokens() throws Exception {
        mvc.perform(delete("/api/jobs/7").header("Authorization", "Bearer " + GOOD)).andExpect(status().isForbidden());
        mvc.perform(get("/api/jobs/7/tokens").header("Authorization", "Bearer " + GOOD)).andExpect(status().isForbidden());
        verify(jobs, never()).delete(any());
    }

    @Test void hashIsSha256HexNotThePlaintext() {
        String h = ApiTokens.hash(GOOD);
        org.assertj.core.api.Assertions.assertThat(h).hasSize(64).doesNotContain("goodtoken");
    }
}
