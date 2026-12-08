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

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Who may read real worker identities in {@code /results?since=}, and how tokens get that right. */
@WebMvcTest(controllers = {JudgmentFeedController.class, ServiceTokenController.class, ApiTokenController.class})
@Import({OidcSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class FeedIdentityWebTest {
    static final String PLAIN = "lh_" + UUID.randomUUID();
    static final String FLAGGED = "lh_" + UUID.randomUUID();
    static final String READ_FLAGGED = "lh_" + UUID.randomUUID();

    @Autowired MockMvc mvc;
    @MockitoBean ApiTokenRepository repo;
    @MockitoBean AppUserRepository users;
    @MockitoBean JobRepository jobRepo;
    @MockitoBean JudgmentFeedService feed;

    @BeforeEach void setup() {
        when(repo.findByTokenHash(ApiTokens.hash(PLAIN))).thenReturn(Optional.of(
                ApiToken.builder().id(1L).name("a").scope(ApiTokenScope.SERVICE).build()));
        when(repo.findByTokenHash(ApiTokens.hash(FLAGGED))).thenReturn(Optional.of(
                ApiToken.builder().id(2L).name("amiwest").scope(ApiTokenScope.SERVICE).includeWorkerIdentity(true).build()));
        when(repo.findByTokenHash(ApiTokens.hash(READ_FLAGGED))).thenReturn(Optional.of(
                ApiToken.builder().id(3L).name("ro").jobId(7L).includeWorkerIdentity(true).build()));
        Job j1 = new Job(); j1.setId(7L); j1.setCreatedByTokenId(1L);
        Job j2 = new Job(); j2.setId(8L); j2.setCreatedByTokenId(2L);
        when(jobRepo.findById(7L)).thenReturn(Optional.of(j1));
        when(jobRepo.findById(8L)).thenReturn(Optional.of(j2));
        when(feed.feed(any(), any(), any(), anyBoolean())).thenReturn(Map.of("judgments", java.util.List.of(), "next_cursor", "0"));
        when(repo.save(any(ApiToken.class))).thenAnswer(i -> { ApiToken t = i.getArgument(0); t.setId(9L); return t; });
    }

    static String b(String t) { return "Bearer " + t; }

    @Test void serviceTokenWithoutTheFlagGetsNoIdentity() throws Exception {
        mvc.perform(get("/api/jobs/7/results?since=").header("Authorization", b(PLAIN))).andExpect(status().isOk());
        verify(feed).feed(7L, "", null, false);
    }
    @Test void serviceTokenWithTheFlagGetsIdentity() throws Exception {
        mvc.perform(get("/api/jobs/8/results?since=").header("Authorization", b(FLAGGED))).andExpect(status().isOk());
        verify(feed).feed(8L, "", null, true);
    }
    @Test void readOnlyTokenWithTheFlagGetsIdentity() throws Exception {
        mvc.perform(get("/api/jobs/7/results?since=2").header("Authorization", b(READ_FLAGGED))).andExpect(status().isOk());
        verify(feed).feed(7L, "2", null, true);
    }
    @Test void adminSessionGetsIdentity() throws Exception {
        mvc.perform(get("/api/jobs/7/results?since=").with(user("root").roles("ADMIN"))).andExpect(status().isOk());
        verify(feed).feed(7L, "", null, true);
    }
    @Test void aCursorTheServiceRejectsIs400() throws Exception {
        when(feed.feed(any(), any(), any(), anyBoolean())).thenThrow(new IllegalArgumentException("cursor does not belong"));
        mvc.perform(get("/api/jobs/7/results?since=99").header("Authorization", b(PLAIN))).andExpect(status().isBadRequest());
    }

    @Test void serviceTokenCreateDefaultsEchoesAndRejectsBadFlag() throws Exception {
        mvc.perform(post("/api/tokens").with(user("root").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.includeWorkerIdentity").value(false));
        mvc.perform(post("/api/tokens").with(user("root").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"amiwest\",\"includeWorkerIdentity\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.includeWorkerIdentity").value(true));
        ArgumentCaptor<ApiToken> c = ArgumentCaptor.forClass(ApiToken.class);
        verify(repo, times(2)).save(c.capture());
        assertThat(c.getAllValues().get(0).isIncludeWorkerIdentity()).isFalse();
        assertThat(c.getAllValues().get(1).isIncludeWorkerIdentity()).isTrue();
        mvc.perform(post("/api/tokens").with(user("root").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\",\"includeWorkerIdentity\":\"yes\"}"))
                .andExpect(status().isBadRequest());
    }
    @Test void jobTokenCreateAcceptsTheFlagToo() throws Exception {
        mvc.perform(post("/api/jobs/7/tokens").with(user("root").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"ro\",\"includeWorkerIdentity\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.includeWorkerIdentity").value(true));
        mvc.perform(post("/api/jobs/7/tokens").with(user("root").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"ro\",\"includeWorkerIdentity\":1}"))
                .andExpect(status().isBadRequest());
    }
}
