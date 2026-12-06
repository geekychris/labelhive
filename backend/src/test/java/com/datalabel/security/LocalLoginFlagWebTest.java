package com.datalabel.security;

import com.datalabel.controller.AuthController;
import com.datalabel.controller.MeController;
import com.datalabel.domain.AppUser;
import com.datalabel.domain.Role;
import com.datalabel.repository.AppUserRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** LOCAL_LOGIN_ENABLED: honoured next to OIDC, and unable to switch standalone sign-in off. */
class LocalLoginFlagWebTest {

    static void givenSam(AppUserRepository users) {
        when(users.findByUsername("sam")).thenReturn(Optional.of(AppUser.builder().id(2L).username("sam")
                .passwordHash(new BCryptPasswordEncoder().encode("correct horse battery")).role(Role.WORKER).build()));
    }

    @WebMvcTest(controllers = {MeController.class, AuthController.class, LoginController.class})
    @Import({OidcSecurityConfig.class, CurrentUser.class})
    @TestPropertySource(properties = {
            "datalabel.oidc.issuer=http://127.0.0.1:9", "datalabel.oidc.client-id=app",
            "datalabel.oidc.client-secret=s", "datalabel.local-login.enabled=true"})  // ggignore: test-only placeholder credentials
    @Nested
    class OidcPlusLocal {
        @Autowired MockMvc mvc;
        @Autowired ApplicationContext ctx;
        @MockitoBean AppUserRepository users;

        @Test void bothSignInsAreOffered() throws Exception {
            assertThat(ctx.getBeansOfType(LocalUserDetailsService.class)).hasSize(1);
            mvc.perform(get("/login")).andExpect(status().isOk())
                    .andExpect(content().string(containsString("<form method=\"post\" action=\"/login\">")))
                    .andExpect(content().string(containsString("href=\"/oauth2/authorization/oidc\">Sign in with 127.0.0.1")));
        }

        @Test void aLocalAccountSignsIn() throws Exception {
            givenSam(users);
            mvc.perform(post("/login").param("username", "sam").param("password", "correct horse battery").with(csrf()))  // ggignore: test-only placeholder credentials
                    .andExpect(status().isFound()).andExpect(redirectedUrl("/"));
        }
    }

    @WebMvcTest(controllers = {MeController.class, AuthController.class, LoginController.class})
    @Import({OidcSecurityConfig.class, CurrentUser.class})
    @TestPropertySource(properties = "datalabel.local-login.enabled=false")
    @Nested
    class StandaloneWithFlagFalse {
        @Autowired MockMvc mvc;
        @Autowired ApplicationContext ctx;
        @MockitoBean AppUserRepository users;

        @Test void isStillStandaloneLocal() throws Exception {
            assertThat(ctx.getBean(SignInMode.class)).isEqualTo(new SignInMode(false, true));
            givenSam(users);
            mvc.perform(post("/login").param("username", "sam").param("password", "correct horse battery").with(csrf()))  // ggignore: test-only placeholder credentials
                    .andExpect(status().isFound()).andExpect(redirectedUrl("/"));
        }
    }
}
