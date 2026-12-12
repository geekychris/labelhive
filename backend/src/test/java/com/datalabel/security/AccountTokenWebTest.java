package com.datalabel.security;

import com.datalabel.controller.*;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Account bearer tokens (READ_ONLY / READ_WRITE) acting as their owner on /api/**. */
@WebMvcTest(controllers = {JobController.class, ReportController.class, UnitController.class, TaskController.class,
        AccountTokenController.class, ServiceTokenController.class, ApiTokenController.class})
@Import({OidcSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class AccountTokenWebTest {
    static String tok() { return "lh_" + UUID.randomUUID(); }
    static final String RO = tok(), RW = tok(), RW_WORKER = tok(), RW_ID = tok(), EXPIRED = tok(), REVOKED = tok(),
            GHOST = tok(), SERVICE = tok(), JOBREAD = tok();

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
    @MockitoBean TaskFeedService feed;
    @MockitoBean JudgmentService judgments;
    @MockitoBean UnitRepository unitRepo;
    @MockitoBean UnitConcernRepository concerns;

    static ApiToken acct(long id, ApiTokenScope s, long owner) {
        return ApiToken.builder().id(id).name("t" + id).scope(s).ownerUserId(owner)
                .expiresAt(Instant.now().plus(Duration.ofDays(30))).build();
    }

    @BeforeEach void setup() {
        AppUser admin = AppUser.builder().id(1L).username("root").role(Role.ADMIN).build();
        AppUser worker = AppUser.builder().id(2L).username("w").role(Role.WORKER).build();
        when(users.findById(1L)).thenReturn(Optional.of(admin));
        when(users.findById(2L)).thenReturn(Optional.of(worker));
        when(users.findByUsername("root")).thenReturn(Optional.of(admin));
        reg(RO, acct(10, ApiTokenScope.READ_ONLY, 1));
        reg(RW, acct(11, ApiTokenScope.READ_WRITE, 1));
        reg(RW_WORKER, acct(12, ApiTokenScope.READ_WRITE, 2));
        ApiToken id = acct(13, ApiTokenScope.READ_WRITE, 1); id.setIncludeWorkerIdentity(true);
        reg(RW_ID, id);
        ApiToken exp = acct(14, ApiTokenScope.READ_ONLY, 1); exp.setExpiresAt(Instant.now().minusSeconds(5));
        reg(EXPIRED, exp);
        ApiToken rev = acct(15, ApiTokenScope.READ_ONLY, 1); rev.setRevokedAt(Instant.now());
        reg(REVOKED, rev);
        reg(GHOST, acct(16, ApiTokenScope.READ_ONLY, 99));
        reg(SERVICE, ApiToken.builder().id(17L).name("svc").scope(ApiTokenScope.SERVICE).build());
        reg(JOBREAD, ApiToken.builder().id(18L).name("jr").scope(ApiTokenScope.JOB_READ).jobId(7L).build());
        Job j = new Job(); j.setId(7L); j.setTasksPerPage(5); j.setEndOfWorkMessage(com.datalabel.domain.EndOfWorkMessage.COMPLETE);
        when(jobs.get(7L)).thenReturn(j);
        when(jobs.list()).thenReturn(java.util.List.of(j));
        when(jobs.create(any())).thenAnswer(i -> i.getArgument(0));
        when(exporter.exportJob(anyLong(), anyBoolean())).thenReturn(Map.of("jobId", 7L));
        when(exporter.exportJob(anyLong())).thenReturn(Map.of("jobId", 7L));
        when(agreement.jobReport(anyLong(), anyBoolean())).thenReturn(Map.of());
        when(agreement.monitor(anyLong(), anyBoolean())).thenReturn(Map.of());
        when(feed.nextPageFor(anyLong(), anyLong(), anyInt())).thenReturn(java.util.List.of());
    }

    private static int anyInt() { return org.mockito.ArgumentMatchers.anyInt(); }

    private void reg(String plain, ApiToken t) {
        t.setTokenHash(ApiTokens.hash(plain));
        when(repo.findByTokenHash(ApiTokens.hash(plain))).thenReturn(Optional.of(t));
    }

    static MockHttpServletRequestBuilder with(MockHttpServletRequestBuilder b, String t) {
        return b.header("Authorization", "Bearer " + t);
    }

    @Test void readOnlyTokenCanGetJobsExportAndReports() throws Exception {
        mvc.perform(with(get("/api/jobs"), RO)).andExpect(status().isOk());
        mvc.perform(with(get("/api/jobs/7/export"), RO)).andExpect(status().isOk());
        mvc.perform(with(get("/api/jobs/7/reports/agreement"), RO)).andExpect(status().isOk());
        mvc.perform(with(get("/api/jobs/7/reports/monitor"), RO)).andExpect(status().isOk());
    }

    @Test void readOnlyTokenIs403OnWrites() throws Exception {
        String json = "{\"name\":\"x\"}";
        mvc.perform(with(post("/api/jobs"), RO).contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isForbidden());
        mvc.perform(with(put("/api/jobs/7"), RO).contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isForbidden());
        mvc.perform(with(delete("/api/jobs/7"), RO)).andExpect(status().isForbidden());
        mvc.perform(with(post("/api/jobs/7/units/bulk"), RO).contentType(MediaType.APPLICATION_JSON).content("[]")).andExpect(status().isForbidden());
        mvc.perform(with(post("/api/jobs/7/clone"), RO)).andExpect(status().isForbidden());
        verify(jobs, never()).create(any());
        verify(jobs, never()).delete(any());
        verify(jobs, never()).update(any(), any());
        verify(jobs, never()).clone(anyLong(), anyBoolean(), anyBoolean(), any());
    }

    @Test void readOnlyTokenCannotUseTaskFeedButReadWriteWorkerCan() throws Exception {
        mvc.perform(with(get("/api/jobs/7/tasks/next"), RO)).andExpect(status().isForbidden());
        mvc.perform(with(get("/api/jobs/7/tasks/next"), RW_WORKER)).andExpect(status().isOk());
        verify(feed).nextPageFor(7L, 2L, 5);
    }

    @Test void readWriteTokenWritesAsOwner() throws Exception {
        mvc.perform(with(post("/api/jobs"), RW).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isOk());
        ArgumentCaptor<Job> c = ArgumentCaptor.forClass(Job.class);
        verify(jobs).create(c.capture());
        assertThat(c.getValue().getCreatedBy()).isEqualTo(1L);
        assertThat(c.getValue().getCreatedByTokenId()).isNull();
    }

    @Test void serviceTokenStillSetsCreatedByTokenId() throws Exception {
        mvc.perform(with(post("/api/jobs"), SERVICE).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isOk());
        ArgumentCaptor<Job> c = ArgumentCaptor.forClass(Job.class);
        verify(jobs).create(c.capture());
        assertThat(c.getValue().getCreatedByTokenId()).isEqualTo(17L);
        assertThat(c.getValue().getCreatedBy()).isNull();
    }

    @Test void tokenRoleIsOwnersCurrentRole() throws Exception {
        mvc.perform(with(get("/api/jobs"), RW_WORKER)).andExpect(status().isOk());
        mvc.perform(with(post("/api/jobs"), RW_WORKER).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mvc.perform(with(get("/api/jobs/7/export"), RW_WORKER)).andExpect(status().isForbidden());
        // the owner is demoted: the same token loses admin routes on the next request
        when(users.findById(1L)).thenReturn(Optional.of(AppUser.builder().id(1L).username("root").role(Role.WORKER).build()));
        mvc.perform(with(get("/api/jobs/7/export"), RW)).andExpect(status().isForbidden());
        mvc.perform(with(get("/api/jobs"), RW)).andExpect(status().isOk());
    }

    @Test void badTokensAre401() throws Exception {
        mvc.perform(get("/api/jobs/7/export")).andExpect(status().isUnauthorized());
        mvc.perform(with(get("/api/jobs"), tok())).andExpect(status().isUnauthorized());
        mvc.perform(with(get("/api/jobs"), "nope")).andExpect(status().isUnauthorized());
        mvc.perform(with(get("/api/jobs"), REVOKED)).andExpect(status().isUnauthorized());
        mvc.perform(with(get("/api/jobs"), EXPIRED)).andExpect(status().isUnauthorized());
        mvc.perform(with(get("/api/jobs"), GHOST)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/jobs").header("Authorization", "Basic abc")).andExpect(status().isUnauthorized());
    }

    @Test void tokenManagementRoutesAreSessionOnly() throws Exception {
        String json = "{\"name\":\"n\",\"scope\":\"READ_ONLY\"}";
        for (String t : new String[]{RW, RO, SERVICE, JOBREAD}) {
            mvc.perform(with(post("/api/account-tokens"), t).contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isForbidden());
            mvc.perform(with(get("/api/account-tokens"), t)).andExpect(status().isForbidden());
        }
        mvc.perform(with(get("/api/tokens"), RW)).andExpect(status().isForbidden());
        mvc.perform(with(post("/api/tokens"), RW).contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isForbidden());
        mvc.perform(with(post("/api/jobs/7/tokens"), RW).contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isForbidden());
        mvc.perform(with(get("/api/admin/local-users"), RW)).andExpect(status().isForbidden());
        verify(repo, never()).save(any());
        // the same call with an admin session works
        when(repo.save(any())).thenAnswer(i -> { ApiToken a = i.getArgument(0); a.setId(50L); return a; });
        mvc.perform(post("/api/account-tokens").with(user("root").roles("ADMIN")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isOk());
    }

    @Test void encodedPathsCannotSidestepTheDenylist() throws Exception {
        for (String t : new String[]{RW, RO}) {
            mvc.perform(with(get(java.net.URI.create("/api/%74okens")), t)).andExpect(status().isForbidden());
            mvc.perform(with(get(java.net.URI.create("/api/%61ccount-tokens")), t)).andExpect(status().isForbidden());
            mvc.perform(with(get(java.net.URI.create("/api/%61dmin/local-users")), t)).andExpect(status().isForbidden());
            mvc.perform(with(get(java.net.URI.create("/api/jobs/7/%74asks/next")), t)).andExpect(status().isForbidden());
            mvc.perform(with(get(java.net.URI.create("/api/jobs/7/%74okens")), t)).andExpect(status().isForbidden());
        }
        mvc.perform(with(post(java.net.URI.create("/api/%74okens")), RW).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"n\"}"))
                .andExpect(status().isForbidden());
        verify(repo, never()).save(any());
    }

    @Test void workerIdentityIsPseudonymisedForTokens() throws Exception {
        mvc.perform(with(get("/api/jobs/7/export"), RW)).andExpect(status().isOk());
        verify(exporter).exportJob(7L, false);
        mvc.perform(with(get("/api/jobs/7/reports/worker/42/gold-mistakes"), RW)).andExpect(status().isForbidden());
        mvc.perform(with(get("/api/jobs/7/export"), RW_ID)).andExpect(status().isOk());
        verify(exporter).exportJob(7L);
        mvc.perform(get("/api/jobs/7/export").with(user("root").roles("ADMIN"))).andExpect(status().isOk());
        verify(exporter, times(2)).exportJob(7L);
    }

    @Test void tokenNeverCreatesSession() throws Exception {
        var res = mvc.perform(with(get("/api/jobs"), RO)).andExpect(status().isOk()).andReturn();
        assertThat(res.getResponse().getHeader("Set-Cookie")).isNull();
        var session = res.getRequest().getSession(false);
        assertThat(session == null || session.getAttribute("SPRING_SECURITY_CONTEXT") == null).isTrue();
        mvc.perform(get("/api/jobs")).andExpect(status().isUnauthorized());
    }

    @Test void mcpPathsAcceptOnlyAdminReadWrite() throws Exception {
        // no controller is mounted for these paths: 404 means the filter and the role rule let the request through
        mvc.perform(with(post("/mcp/x"), RW)).andExpect(status().isNotFound());
        mvc.perform(with(get("/sse"), RW)).andExpect(status().isNotFound());
        mvc.perform(with(get("/sse"), RO)).andExpect(status().isForbidden());
        mvc.perform(with(post("/mcp/x"), RO)).andExpect(status().isForbidden());
        mvc.perform(with(post("/mcp/x"), RW_WORKER)).andExpect(status().isForbidden());
        mvc.perform(post("/mcp/x")).andExpect(status().isUnauthorized());
    }
}
