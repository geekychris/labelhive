package com.datalabel.controller;

import com.datalabel.domain.*;
import com.datalabel.repository.*;
import com.datalabel.security.*;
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
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = AccountTokenController.class)
@Import({OidcSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class AccountTokenControllerWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean ApiTokenRepository repo;
    @MockitoBean AppUserRepository users;

    @BeforeEach void setup() {
        when(users.findByUsername("root")).thenReturn(Optional.of(AppUser.builder().id(1L).username("root").role(Role.ADMIN).build()));
        when(users.findById(1L)).thenReturn(Optional.of(AppUser.builder().id(1L).username("root").role(Role.ADMIN).build()));
        when(users.findById(2L)).thenReturn(Optional.of(AppUser.builder().id(2L).username("svc").role(Role.WORKER).build()));
        when(repo.save(any())).thenAnswer(i -> { ApiToken a = i.getArgument(0); if (a.getId() == null) a.setId(9L); return a; });
    }

    MockHttpServletRequestBuilder issue(String json) {
        return post("/api/account-tokens").with(user("root").roles("ADMIN")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json);
    }

    @Test void adminIssuesShownOnce() throws Exception {
        String body = mvc.perform(issue("{\"name\":\"steward\",\"scope\":\"READ_ONLY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value(org.hamcrest.Matchers.startsWith("lh_")))
                .andExpect(jsonPath("$.scope").value("READ_ONLY"))
                .andExpect(jsonPath("$.ownerUserId").value(1))
                .andExpect(jsonPath("$.tokenHash").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        ArgumentCaptor<ApiToken> c = ArgumentCaptor.forClass(ApiToken.class);
        verify(repo).save(c.capture());
        String plain = com.fasterxml.jackson.databind.json.JsonMapper.builder().build().readTree(body).get("token").asText();
        assertThat(c.getValue().getTokenHash()).isEqualTo(ApiTokens.hash(plain)).isNotEqualTo(plain);
        assertThat(c.getValue().getExpiresAt()).isBetween(Instant.now().plus(Duration.ofDays(89)), Instant.now().plus(Duration.ofDays(91)));
        assertThat(c.getValue().getCreatedByUserId()).isEqualTo(1L);

        when(repo.findByScopeIn(any())).thenReturn(List.of(c.getValue()));
        mvc.perform(get("/api/account-tokens").with(user("root").roles("ADMIN"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].token").doesNotExist()).andExpect(jsonPath("$[0].tokenHash").doesNotExist())
                .andExpect(jsonPath("$[0].name").value("steward"));
    }

    @Test void adminMayNameAnotherOwner() throws Exception {
        mvc.perform(issue("{\"name\":\"n\",\"scope\":\"READ_WRITE\",\"ownerUserId\":2,\"expiresInDays\":7}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ownerUserId").value(2));
    }

    @Test void issueValidation() throws Exception {
        for (String bad : new String[]{
                "{\"name\":\" \",\"scope\":\"READ_ONLY\"}", "{\"scope\":\"READ_ONLY\"}",
                "{\"name\":\"n\",\"scope\":\"JOB_READ\"}", "{\"name\":\"n\",\"scope\":\"SERVICE\"}", "{\"name\":\"n\"}",
                "{\"name\":\"n\",\"scope\":\"READ_ONLY\",\"ownerUserId\":77}",
                "{\"name\":\"n\",\"scope\":\"READ_ONLY\",\"expiresInDays\":0}",
                "{\"name\":\"n\",\"scope\":\"READ_ONLY\",\"expiresInDays\":366}",
                "{\"name\":\"n\",\"scope\":\"READ_ONLY\",\"expiresInDays\":\"x\"}"}) {
            mvc.perform(issue(bad)).andExpect(status().isBadRequest());
        }
        verify(repo, never()).save(any());
        mvc.perform(post("/api/account-tokens").with(user("lab").roles("WORKER")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"n\",\"scope\":\"READ_ONLY\"}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/account-tokens").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isUnauthorized());
    }

    @Test void revokeIsIdempotentAndScoped() throws Exception {
        ApiToken t = ApiToken.builder().id(5L).name("t").scope(ApiTokenScope.READ_ONLY).ownerUserId(1L).tokenHash("h").build();
        ApiToken svc = ApiToken.builder().id(6L).name("s").scope(ApiTokenScope.SERVICE).tokenHash("h2").build();
        ApiToken jr = ApiToken.builder().id(7L).name("j").scope(ApiTokenScope.JOB_READ).jobId(1L).tokenHash("h3").build();
        when(repo.findById(5L)).thenReturn(Optional.of(t));
        when(repo.findById(6L)).thenReturn(Optional.of(svc));
        when(repo.findById(7L)).thenReturn(Optional.of(jr));
        mvc.perform(delete("/api/account-tokens/5").with(user("root").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());
        Instant first = t.getRevokedAt();
        assertThat(first).isNotNull();
        assertThat(t.getRevokedByUserId()).isEqualTo(1L);
        mvc.perform(delete("/api/account-tokens/5").with(user("root").roles("ADMIN")).with(csrf())).andExpect(status().isNoContent());
        assertThat(t.getRevokedAt()).isEqualTo(first);
        mvc.perform(delete("/api/account-tokens/6").with(user("root").roles("ADMIN")).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(delete("/api/account-tokens/7").with(user("root").roles("ADMIN")).with(csrf())).andExpect(status().isNotFound());
        assertThat(svc.getRevokedAt()).isNull();
        assertThat(jr.getRevokedAt()).isNull();
    }
}
