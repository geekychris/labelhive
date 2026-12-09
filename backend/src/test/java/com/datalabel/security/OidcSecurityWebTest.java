package com.datalabel.security;

import com.datalabel.controller.AuthController;
import com.datalabel.controller.MeController;
import com.datalabel.domain.AppUser;
import com.datalabel.domain.Role;
import com.datalabel.repository.AppUserRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import com.datalabel.security.LoginController;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** The deployed security model: OIDC sign-in, 401 for API, redirect for browsers, roles, no debug header. */
@WebMvcTest(controllers = {MeController.class, AuthController.class, LoginController.class})
@Import({OidcSecurityConfig.class, CurrentUser.class})
@TestPropertySource(properties = {
        "datalabel.oidc.client-id=labelhive",
        "datalabel.oidc.client-secret=test-only-not-a-secret",  // ggignore: test-only placeholder credentials
        "datalabel.oidc.scopes=openid profile email groups",
})
class OidcSecurityWebTest {

    static final FakeProvider provider = new FakeProvider();

    @DynamicPropertySource static void issuer(DynamicPropertyRegistry r) {
        r.add("datalabel.oidc.issuer", provider::issuer);
    }

    @AfterAll static void stop() { provider.close(); }

    @Autowired MockMvc mvc;
    @Autowired org.springframework.context.ApplicationContext ctx;
    @MockitoBean AppUserRepository users;

    @BeforeEach void setup() {
        when(users.findByOidcSubject("pau_alice")).thenReturn(Optional.of(
                AppUser.builder().id(12L).username("alice").oidcSubject("pau_alice").role(Role.WORKER).build()));
        when(users.findByOidcSubject("pau_chris")).thenReturn(Optional.of(
                AppUser.builder().id(1L).username("chris").oidcSubject("pau_chris").role(Role.ADMIN).build()));
    }

    private static RequestPostProcessor as(String sub, String username, String role) {
        OidcIdToken token = OidcIdToken.withTokenValue("id-token").issuer(provider.issuer()).subject(sub)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300))
                .claim("preferred_username", username).claim("roles", List.of(role)).build();
        var authorities = RoleMapper.authorities(new RoleMapper().knownRoles(List.of(role)));
        ClientRegistration reg = ClientRegistration.withRegistrationId(OidcSecurityConfig.REGISTRATION_ID)
                .clientId("labelhive").authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}").scope("openid")
                .authorizationUri(provider.issuer() + "/authorize").tokenUri(provider.issuer() + "/token")
                .jwkSetUri(provider.issuer() + "/jwks").build();
        return oidcLogin().clientRegistration(reg)
                .oidcUser(new DefaultOidcUser(authorities, token, "preferred_username"));
    }

    private static RequestPostProcessor lanPort8443() {
        return r -> { r.setScheme("https"); r.setSecure(true); r.setServerName("labelhive.example.com"); r.setServerPort(8443); return r; };
    }

    @Test void unauthenticatedApiCallIs401() throws Exception {
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/jobs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header("Accept", "text/html")).andExpect(status().isUnauthorized());
    }

    @Test void apiCallRejectedWith401IsNotSavedAsThePostSignInTarget() throws Exception {
        // A SPA fetch() sends Accept: */* and no X-Requested-With; it must not become the post-login redirect.
        var res = mvc.perform(get("/api/jobs").header("Accept", "*/*")).andExpect(status().isUnauthorized()).andReturn();
        var session = res.getRequest().getSession(false);
        Object saved = session == null ? null : session.getAttribute("SPRING_SECURITY_SAVED_REQUEST");
        assertThat(saved).as("saved request after a 401 API call").isNull();
    }

    @Test void deepUiLinkIsSavedAsThePostSignInTargetWithoutContinueParam() throws Exception {
        var res = mvc.perform(get("/work").header("Accept", "text/html")).andExpect(status().isFound()).andReturn();
        var session = res.getRequest().getSession(false);
        Object saved = session == null ? null : session.getAttribute("SPRING_SECURITY_SAVED_REQUEST");
        assertThat(saved).isNotNull();
        assertThat(((org.springframework.security.web.savedrequest.SavedRequest) saved).getRedirectUrl())
                .endsWith("/work").doesNotContain("continue");
    }

    @Test void registrationIdIsNeutral() {
        assertThat(OidcSecurityConfig.REGISTRATION_ID).isEqualTo("oidc");
        assertThat(OidcSecurityConfig.LOGIN_PATH).isEqualTo("/oauth2/authorization/oidc");
    }

    @Test void unauthenticatedBrowserGoesToLoginAndOnToTheProvider() throws Exception {
        mvc.perform(get("/work/3").header("Accept", "text/html"))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("http://localhost/login"));
        // OIDC only: the login page is a straight redirect to the provider.
        mvc.perform(get("/login"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/oauth2/authorization/oidc"));
    }

    @Test void loginStartRedirectsToTheDiscoveredAuthorizeEndpointWithPkceAndScopes() throws Exception {
        mvc.perform(get("/oauth2/authorization/oidc"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", allOf(
                        startsWith(provider.issuer() + "/authorize?"),
                        containsString("client_id=labelhive"),
                        containsString("code_challenge_method=S256"),
                        containsString("scope=openid%20profile%20email%20groups"),
                        containsString("redirect_uri=http://localhost/login/oauth2/code/oidc"))));
    }

    @Test void loginStartFollowsTheLanPort() throws Exception {
        mvc.perform(get("/oauth2/authorization/oidc").with(lanPort8443()))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", allOf(
                        startsWith("http://127.0.0.1:8443/authorize?"),
                        containsString("redirect_uri=https://labelhive.example.com:8443/login/oauth2/code/oidc"))));
    }

    @Test void localLoginIsRefusedWhenOidcIsSetWithoutTheFlag() throws Exception {
        var r = mvc.perform(post("/login").param("username", "admin").param("password", "whatever-long-enough").with(csrf()))  // ggignore: test-only placeholder credentials
                .andReturn().getResponse();
        assertThat(r.getStatus()).isBetween(400, 499);
        verify(users, never()).findByUsername(any());
        assertThat(ctx.getBeansOfType(LocalUserDetailsService.class)).isEmpty();
        assertThat(ctx.getBeansOfType(LocalAdminBootstrap.class)).isEmpty();
    }

    @Test void debugHeaderIsIgnored() throws Exception {
        mvc.perform(get("/api/me").header("X-User-Id", "1")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").header("X-User-Id", "demo")).andExpect(status().isUnauthorized());
        // A signed-in labeler stays herself whatever the header says.
        mvc.perform(get("/api/me").header("X-User-Id", "chris").with(as("pau_alice", "alice", "labeler")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"));
    }

    @Test void meReportsUsernameAndRoles() throws Exception {
        mvc.perform(get("/api/me").with(as("pau_alice", "alice", "labeler")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.roles[0]").value("labeler"))
                .andExpect(jsonPath("$.roles.length()").value(1))
                .andExpect(jsonPath("$.role").value("WORKER"))
                .andExpect(jsonPath("$.sub").value("pau_alice"))
                .andExpect(jsonPath("$.debug").value(false));
        mvc.perform(get("/api/me").with(as("pau_chris", "chris", "admin")))
                .andExpect(jsonPath("$.roles[0]").value("admin"))
                .andExpect(jsonPath("$.role").value("ADMIN"));
        mvc.perform(get("/api/auth/me").with(as("pau_chris", "chris", "admin")))
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.username").value("chris"));
    }

    @Test void labelersCannotReachAdminApisOrMcp() throws Exception {
        var alice = as("pau_alice", "alice", "labeler");
        mvc.perform(get("/api/admin/concerns").with(alice)).andExpect(status().isForbidden());
        mvc.perform(get("/api/jobs/1/units").with(alice)).andExpect(status().isForbidden());
        mvc.perform(get("/api/jobs/1/reports/monitor").with(alice)).andExpect(status().isForbidden());
        mvc.perform(get("/sse").with(alice)).andExpect(status().isForbidden());
        mvc.perform(post("/api/jobs").with(alice).with(csrf())).andExpect(status().isForbidden());
    }

    @Test void labelerAndAdminPassTheWorkerRoutes() throws Exception {
        // No controller is mounted for these in this slice: 404 means security let it through.
        for (var who : List.of(as("pau_alice", "alice", "labeler"), as("pau_chris", "chris", "admin"))) {
            mvc.perform(get("/api/jobs").with(who)).andExpect(status().isNotFound());
            mvc.perform(get("/api/jobs/1/tasks/next").with(who)).andExpect(status().isNotFound());
        }
        mvc.perform(get("/api/admin/concerns").with(as("pau_chris", "chris", "admin"))).andExpect(status().isNotFound());
    }

    @Test void mcpNeedsAuthentication() throws Exception {
        mvc.perform(get("/sse")).andExpect(status().isUnauthorized());
        mvc.perform(post("/mcp/message")).andExpect(status().isUnauthorized());
    }

    @Test void healthIsOpen() throws Exception {
        // No actuator in this slice: anything but 401/302 means it is not behind sign-in.
        int s = mvc.perform(get("/actuator/health")).andReturn().getResponse().getStatus();
        assertThat(s).isNotIn(401, 302, 403);
    }

    @Test void stateChangingApiCallsNeedTheCsrfToken() throws Exception {
        mvc.perform(post("/api/admin/concerns/1/dismiss").with(as("pau_chris", "chris", "admin")))
                .andExpect(status().isForbidden());
    }

    @Test void logoutGoesToTheProvidersEndSession() throws Exception {
        mvc.perform(post("/logout").with(as("pau_chris", "chris", "admin")).with(csrf()))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", allOf(
                        startsWith(provider.issuer() + "/logout?"),
                        containsString("id_token_hint=id-token"),
                        containsString("post_logout_redirect_uri=http://localhost/"))));
        mvc.perform(post("/logout").with(as("pau_chris", "chris", "admin")).with(csrf()).with(lanPort8443()))
                .andExpect(header().string("Location", allOf(
                        startsWith("http://127.0.0.1:8443/logout?"),
                        containsString("post_logout_redirect_uri=https://labelhive.example.com:8443/"))));
    }
}
