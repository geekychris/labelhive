package com.datalabel.security;

import com.datalabel.controller.UnitController;
import com.datalabel.domain.ApiToken;
import com.datalabel.domain.Unit;
import com.datalabel.repository.ApiTokenRepository;
import com.datalabel.repository.AppUserRepository;
import com.datalabel.repository.JudgmentRepository;
import com.datalabel.service.UnitService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A token for one job must not read another job's unit through its own job's path. */
@WebMvcTest(controllers = UnitController.class)
@Import({OidcSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class ApiTokenUnitScopeWebTest {
    static final String TOKEN = "lh_" + UUID.randomUUID();

    @Autowired MockMvc mvc;
    @MockitoBean com.datalabel.service.WorkerPseudonyms workerPseudonyms;
    @MockitoBean ApiTokenRepository repo;
    @MockitoBean AppUserRepository users;
    @MockitoBean JudgmentRepository judgments;
    @MockitoBean UnitService units;

    @BeforeEach void setup() {
        when(repo.findByTokenHash(ApiTokens.hash(TOKEN))).thenReturn(Optional.of(
                ApiToken.builder().id(1L).name("ds").jobId(7L).tokenHash(ApiTokens.hash(TOKEN)).build()));
        Unit other = mock(Unit.class);
        when(other.getJobId()).thenReturn(8L);
        when(units.get(16L)).thenReturn(other);
    }

    @Test void tokenForJob7Gets404OnAnotherJobsUnit() throws Exception {
        mvc.perform(get("/api/jobs/7/units/16").header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isNotFound());
    }
}
