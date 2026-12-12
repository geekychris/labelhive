package com.datalabel.security;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.datalabel.controller.AuthController;
import com.datalabel.controller.LocalUserController;
import com.datalabel.controller.MeController;
import com.datalabel.domain.AppUser;
import com.datalabel.domain.Role;
import com.datalabel.repository.AppUserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Standalone: no OIDC settings at all, local accounts sign in. */
@WebMvcTest(controllers = {MeController.class, AuthController.class, LoginController.class, LocalUserController.class})
@Import({OidcSecurityConfig.class, CurrentUser.class, ApiTokens.class})
class LocalSecurityWebTest {

    static final String PASSWORD = "correct horse battery";

    @Autowired MockMvc mvc;
    @Autowired ApplicationContext ctx;
    @MockitoBean AppUserRepository users;
    @MockitoBean com.datalabel.repository.ApiTokenRepository tokenRepo;
    private ListAppender<ILoggingEvent> lines;

    @BeforeEach void setup() {
        BCryptPasswordEncoder enc = new BCryptPasswordEncoder();
        when(users.findByUsername("admin")).thenReturn(Optional.of(
                AppUser.builder().id(1L).username("admin").passwordHash(enc.encode(PASSWORD)).role(Role.ADMIN).build()));
        when(users.findByUsername("sam")).thenReturn(Optional.of(
                AppUser.builder().id(2L).username("sam").passwordHash(enc.encode(PASSWORD)).role(Role.WORKER).build()));
        when(users.findByUsername("oidcperson")).thenReturn(Optional.of(
                AppUser.builder().id(3L).username("oidcperson").passwordHash("!oidc").oidcSubject("s").role(Role.ADMIN).build()));
        when(users.findByUsername("norole")).thenReturn(Optional.of(
                AppUser.builder().id(4L).username("norole").passwordHash(enc.encode(PASSWORD)).build()));
        lines = new ListAppender<>();
        lines.start();
        ((Logger) LoggerFactory.getLogger(SignInLog.LOGGER)).addAppender(lines);
    }

    @AfterEach void detach() { ((Logger) LoggerFactory.getLogger(SignInLog.LOGGER)).detachAppender(lines); }

    private List<String> logged() { return lines.list.stream().map(ILoggingEvent::getFormattedMessage).toList(); }

    private MockHttpSession signIn(String name, String password) throws Exception {
        MvcResult r = mvc.perform(post("/login").param("username", name).param("password", password).with(csrf()))  // ggignore: test-only placeholder credentials
                .andExpect(status().isFound()).andReturn();
        assertThat(r.getResponse().getRedirectedUrl()).as("redirect after sign-in").isEqualTo("/");
        return (MockHttpSession) r.getRequest().getSession(false);
    }

    @Test void startsWithNoOidcBeansAndTheLocalOnes() {
        assertThat(ctx.getBeansOfType(LazyOidcClientRegistrationRepository.class)).isEmpty();
        assertThat(ctx.getBeansOfType(OidcSignInUserService.class)).isEmpty();
        assertThat(ctx.getBeansOfType(LocalUserDetailsService.class)).hasSize(1);
        assertThat(ctx.getBean(SignInMode.class)).isEqualTo(new SignInMode(false, true));
    }

    @Test void theLoginPageIsAFormWithoutAProviderLink() throws Exception {
        mvc.perform(get("/login"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("<form method=\"post\" action=\"/login\">"),
                        containsString("name=\"_csrf\""),
                        containsString("name=\"username\""),
                        containsString("name=\"password\""),
                        not(containsString("/oauth2/authorization")))));
    }

    @Test void unauthenticatedBrowserGoesToLoginAndApiGets401() throws Exception {
        mvc.perform(get("/work/3").header("Accept", "text/html"))
                .andExpect(status().isFound()).andExpect(redirectedUrl("http://localhost/login"));
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/sse")).andExpect(status().isUnauthorized());
    }

    @Test void theAdminSignsInAndIsDescribedByApiMe() throws Exception {
        MockHttpSession s = signIn("admin", PASSWORD);
        mvc.perform(get("/api/me").session(s))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("admin"))
                .andExpect(jsonPath("$.roles[0]").value("admin"))
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.debug").value(false));
        assertThat(logged()).containsExactly("signin ok mode=local sub=- user=admin role=ADMIN");
    }

    @Test void aWrongPasswordIsRefusedAndLogged() throws Exception {
        MvcResult r = mvc.perform(post("/login").param("username", "admin").param("password", "nope").with(csrf()))  // ggignore: test-only placeholder credentials
                .andExpect(status().isFound()).andExpect(redirectedUrl("/login?error")).andReturn();
        assertThat(r.getRequest().getSession(false)).isNull();
        assertThat(logged()).containsExactly("signin refused mode=local reason=bad_credentials sub=- user=admin");
        assertThat(logged().get(0)).doesNotContain("nope");
        mvc.perform(get("/login").param("error", "")).andExpect(content().string(containsString("wrong username or password")));
    }

    @Test void unknownOidcOnlyAndRolelessAccountsCannotSignIn() throws Exception {
        for (String name : List.of("nobody", "oidcperson", "norole")) {
            MvcResult r = mvc.perform(post("/login").param("username", name).param("password", PASSWORD).with(csrf()))  // ggignore: test-only placeholder credentials
                    .andExpect(redirectedUrl("/login?error")).andReturn();
            assertThat(r.getRequest().getSession(false)).isNull();
        }
        assertThat(logged()).hasSize(3);
    }

    @Test void loginNeedsTheCsrfToken() throws Exception {
        mvc.perform(post("/login").param("username", "admin").param("password", PASSWORD))  // ggignore: test-only placeholder credentials
                .andExpect(status().isForbidden());
    }

    @Test void aLabelerCanListJobsButNotUseAdminRoutes() throws Exception {
        MockHttpSession s = signIn("sam", PASSWORD);
        // No controller for these in this slice: 404 means security let it through.
        mvc.perform(get("/api/jobs").session(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/jobs/1/tasks/next").session(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/concerns").session(s)).andExpect(status().isForbidden());
        mvc.perform(get("/sse").session(s)).andExpect(status().isForbidden());
        mvc.perform(get("/api/me").session(s)).andExpect(jsonPath("$.roles[0]").value("labeler"));
    }

    @Test void theDebugHeaderIsIgnored() throws Exception {
        mvc.perform(get("/api/me").header("X-User-Id", "admin")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").header("X-User-Id", "1")).andExpect(status().isUnauthorized());
        MockHttpSession s = signIn("sam", PASSWORD);
        mvc.perform(get("/api/me").header("X-User-Id", "admin").session(s))
                .andExpect(jsonPath("$.username").value("sam"));
    }

    @Test void signOutEndsTheSessionAndGoesHome() throws Exception {
        MockHttpSession s = signIn("sam", PASSWORD);
        mvc.perform(post("/logout").session(s).with(csrf()))
                .andExpect(status().isFound()).andExpect(redirectedUrl("/"));
        assertThat(s.isInvalid()).isTrue();
    }

    @Test void anAdminAddsALocalLabeler() throws Exception {
        when(users.save(any(AppUser.class))).thenAnswer(i -> {
            AppUser u = i.getArgument(0);
            u.setId(10L);
            return u;
        });
        String body = "{\"username\":\"newbie\",\"password\":\"long-enough-pass\",\"role\":\"labeler\"}";
        mvc.perform(post("/api/admin/local-users").with(user("admin").roles("ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.username").value("newbie"))
                .andExpect(jsonPath("$.role").value("WORKER"))
                .andExpect(jsonPath("$.loginable").value(true));
        verify(users).save(argThat(u -> u.getRole() == Role.WORKER && u.getPasswordHash().startsWith("$2")
                && !u.getPasswordHash().contains("long-enough-pass")));
    }

    @Test void addingAccountsIsAdminOnlyAndValidated() throws Exception {
        String ok = "{\"username\":\"newbie\",\"password\":\"long-enough-pass\",\"role\":\"labeler\"}";
        mvc.perform(post("/api/admin/local-users").with(user("sam").roles("LABELER", "WORKER")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(ok)).andExpect(status().isForbidden());
        var admin = user("admin").roles("ADMIN");
        for (String bad : List.of(
                "{\"username\":\"x\",\"password\":\"long-enough-pass\",\"role\":\"labeler\"}",
                "{\"username\":\"newbie\",\"password\":\"short\",\"role\":\"labeler\"}",
                "{\"username\":\"newbie\",\"password\":\"long-enough-pass\",\"role\":\"root\"}",
                "{\"username\":\"sam\",\"password\":\"long-enough-pass\",\"role\":\"labeler\"}")) {
            int status = mvc.perform(post("/api/admin/local-users").with(admin).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content(bad)).andReturn().getResponse().getStatus();
            assertThat(status).isIn(400, 409);
        }
        verify(users, never()).save(any());
    }

    @Test void accountTokenAuthenticatesInStandaloneMode() throws Exception {
        String plain = "lh_" + java.util.UUID.randomUUID();
        when(users.findById(1L)).thenReturn(Optional.of(AppUser.builder().id(1L).username("admin").role(Role.ADMIN).build()));
        when(tokenRepo.findByTokenHash(ApiTokens.hash(plain))).thenReturn(Optional.of(
                com.datalabel.domain.ApiToken.builder().id(1L).scope(com.datalabel.domain.ApiTokenScope.READ_ONLY).ownerUserId(1L).build()));
        mvc.perform(get("/api/me").header("Authorization", "Bearer " + plain))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("admin"));
    }
}
