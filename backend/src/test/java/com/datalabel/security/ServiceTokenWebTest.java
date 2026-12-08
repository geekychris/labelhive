package com.datalabel.security;

import com.datalabel.controller.JobController;
import com.datalabel.controller.ServiceTokenController;
import com.datalabel.controller.UnitController;
import com.datalabel.domain.*;
import com.datalabel.repository.*;
import com.datalabel.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** SERVICE tokens: create jobs, drive only their own, nothing else. */
@WebMvcTest(controllers = {JobController.class, UnitController.class, ServiceTokenController.class})
@Import({OidcSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class ServiceTokenWebTest {
    static final String SVC = "lh_" + UUID.randomUUID();
    static final String READ = "lh_" + UUID.randomUUID();
    static final String REVOKED = "lh_" + UUID.randomUUID();
    static final String JSON = "{\"name\":\"s\",\"templateType\":\"FREE_TEXT\",\"templateConfig\":{}}";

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

    @BeforeEach void setup() {
        when(repo.findByTokenHash(ApiTokens.hash(SVC))).thenReturn(Optional.of(
                ApiToken.builder().id(1L).name("survey").scope(ApiTokenScope.SERVICE).build()));
        when(repo.findByTokenHash(ApiTokens.hash(READ))).thenReturn(Optional.of(
                ApiToken.builder().id(2L).name("ds").jobId(7L).build()));
        when(repo.findByTokenHash(ApiTokens.hash(REVOKED))).thenReturn(Optional.of(
                ApiToken.builder().id(3L).name("old").scope(ApiTokenScope.SERVICE).revokedAt(java.time.Instant.now()).build()));
        Job mine = new Job(); mine.setId(7L); mine.setCreatedByTokenId(1L);
        Job theirs = new Job(); theirs.setId(8L); theirs.setCreatedByTokenId(55L);
        Job admins = new Job(); admins.setId(9L);
        when(jobRepo.findById(7L)).thenReturn(Optional.of(mine));
        when(jobRepo.findById(8L)).thenReturn(Optional.of(theirs));
        when(jobRepo.findById(9L)).thenReturn(Optional.of(admins));
        when(jobs.create(any(Job.class))).thenAnswer(i -> { Job j = i.getArgument(0); j.setId(7L); return j; });
        when(units.bulkImport(any(), any())).thenReturn(Map.of("created", 1));
        when(results.results(any(), any(), any())).thenReturn(Map.of("jobId", 7));
        when(units.list(any())).thenReturn(java.util.List.of());
        when(jobs.get(7L)).thenReturn(mine);
    }

    String bearer(String t) { return "Bearer " + t; }

    @Test void serviceTokenCreatesAJobAndItIsStampedWithTheToken() throws Exception {
        mvc.perform(post("/api/jobs").header("Authorization", bearer(SVC)).contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.replace("}}", "},\"createdByTokenId\":99,\"id\":5}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(7));
        ArgumentCaptor<Job> c = ArgumentCaptor.forClass(Job.class);
        verify(jobs).create(c.capture());
        assertThat(c.getValue().getCreatedByTokenId()).isEqualTo(1L);   // body value ignored
        assertThat(c.getValue().getCreatedBy()).isNull();
    }

    @Test void serviceTokenDrivesTheJobItCreated() throws Exception {
        mvc.perform(post("/api/jobs/7/units/bulk").header("Authorization", bearer(SVC))
                .contentType(MediaType.APPLICATION_JSON).content("{\"units\":[]}")).andExpect(status().isOk());
        mvc.perform(get("/api/jobs/7/units").header("Authorization", bearer(SVC))).andExpect(status().isOk());
        mvc.perform(get("/api/jobs/7/results").header("Authorization", bearer(SVC))).andExpect(status().isOk());
        mvc.perform(get("/api/jobs/7").header("Authorization", bearer(SVC))).andExpect(status().isOk());
    }

    @Test void serviceTokenIsRefusedOnAnotherJobsAndAdminJobs() throws Exception {
        for (String id : new String[]{"8", "9", "404"}) {
            mvc.perform(get("/api/jobs/" + id + "/results").header("Authorization", bearer(SVC))).andExpect(status().isForbidden());
            mvc.perform(post("/api/jobs/" + id + "/units/bulk").header("Authorization", bearer(SVC))
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        }
        verifyNoInteractions(units);
    }

    @Test void serviceTokenIsRefusedOnEverythingElse() throws Exception {
        String a = bearer(SVC);
        mvc.perform(get("/api/jobs").header("Authorization", a)).andExpect(status().isForbidden());
        mvc.perform(get("/api/jobs/7/tasks").header("Authorization", a)).andExpect(status().isForbidden());
        mvc.perform(get("/api/jobs/7/export").header("Authorization", a)).andExpect(status().isForbidden());
        mvc.perform(get("/api/jobs/7/tokens").header("Authorization", a)).andExpect(status().isForbidden());
        mvc.perform(get("/api/tokens").header("Authorization", a)).andExpect(status().isForbidden());
        mvc.perform(post("/api/tokens").header("Authorization", a).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"x\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/users").header("Authorization", a)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/anything").header("Authorization", a)).andExpect(status().isForbidden());
        mvc.perform(post("/api/jobs/7/clone").header("Authorization", a).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/jobs/7").header("Authorization", a)).andExpect(status().isForbidden());
        mvc.perform(put("/api/jobs/7").header("Authorization", a).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        verify(jobs, never()).delete(any());
        verify(jobs, never()).update(any(), any());
        verify(jobs, never()).clone(any(), anyBoolean(), anyBoolean(), any());
    }

    @Test void serviceTokenCanUnarchiveOnlyItsOwnJob() throws Exception {
        when(units.unarchiveByExternalIds(any(), any())).thenReturn(Map.of("unarchived", 1));
        mvc.perform(post("/api/jobs/7/units/unarchive").header("Authorization", bearer(SVC))
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalIds\":[\"a\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unarchived").value(1));
        for (String id : new String[]{"8", "9", "404"})
            mvc.perform(post("/api/jobs/" + id + "/units/unarchive").header("Authorization", bearer(SVC))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"externalIds\":[\"a\"]}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/jobs/7/units/unarchive").header("Authorization", bearer(READ))
                .contentType(MediaType.APPLICATION_JSON).content("{\"externalIds\":[\"a\"]}")).andExpect(status().isForbidden());
        verify(units, times(1)).unarchiveByExternalIds(any(), any());
    }

    @Test void jobReadTokenStillCannotPost() throws Exception {
        mvc.perform(post("/api/jobs").header("Authorization", bearer(READ)).contentType(MediaType.APPLICATION_JSON).content(JSON))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/jobs/7/units/bulk").header("Authorization", bearer(READ)).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isForbidden());
        mvc.perform(get("/api/jobs/7/results").header("Authorization", bearer(READ))).andExpect(status().isOk());
        mvc.perform(get("/api/jobs/7/export").header("Authorization", bearer(READ))).andExpect(status().isOk());
    }

    @Test void revokedOrUnknownTokenIs401() throws Exception {
        mvc.perform(post("/api/jobs").header("Authorization", bearer(REVOKED)).contentType(MediaType.APPLICATION_JSON).content(JSON))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/jobs").header("Authorization", "Bearer lh_unknown").contentType(MediaType.APPLICATION_JSON).content(JSON))
                .andExpect(status().isUnauthorized());
    }

    @Test void cookieSessionPostStillNeedsCsrf() throws Exception {
        mvc.perform(post("/api/tokens").with(user("a").roles("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"x\"}")).andExpect(status().isForbidden());
    }

    @Test void tokenEndpointsAreAdminSessionOnly() throws Exception {
        when(repo.save(any(ApiToken.class))).thenAnswer(i -> { ApiToken t = i.getArgument(0); t.setId(5L); return t; });
        mvc.perform(post("/api/tokens").with(user("a").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"survey-app\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.scope").value("SERVICE"))
                .andExpect(jsonPath("$.token").value(org.hamcrest.Matchers.startsWith("lh_")));
        mvc.perform(post("/api/tokens").with(user("w").roles("WORKER")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"x\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/tokens").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isUnauthorized());
    }
}
