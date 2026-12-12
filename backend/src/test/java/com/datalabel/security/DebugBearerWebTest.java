package com.datalabel.security;

import com.datalabel.controller.MeController;
import com.datalabel.domain.AppUser;
import com.datalabel.domain.Role;
import com.datalabel.repository.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** On the debug profile a Bearer header changes nothing: identity still comes from X-User-Id or the demo user. */
@WebMvcTest(controllers = MeController.class)
@ActiveProfiles("debug")
@Import({DebugSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class DebugBearerWebTest {
    @Autowired MockMvc mvc;
    @MockitoBean AppUserRepository users;
    @MockitoBean com.datalabel.repository.ApiTokenRepository tokenRepo;

    @Test void bearerIsIgnoredInDebug() throws Exception {
        when(users.findByUsername("demo")).thenReturn(Optional.of(AppUser.builder().id(1L).username("demo").role(Role.ADMIN).build()));
        when(users.findByUsername("alice")).thenReturn(Optional.of(AppUser.builder().id(2L).username("alice").role(Role.WORKER).build()));
        mvc.perform(get("/api/me")).andExpect(status().isOk()).andExpect(jsonPath("$.username").value("demo"));
        mvc.perform(get("/api/me").header("Authorization", "Bearer lh_bogus")).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("demo"));
        mvc.perform(get("/api/me").header("Authorization", "Bearer lh_bogus").header("X-User-Id", "alice"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("alice"));
        verifyNoInteractions(tokenRepo);
    }
}
