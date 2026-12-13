package com.datalabel.security;

import com.datalabel.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.security.web.authentication.logout.SimpleUrlLogoutSuccessHandler;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;


/**
 * Sign-in for every profile except {@code debug}. Two sources of identity, chosen by the
 * settings ({@link SignInMode}):
 * <ul>
 *   <li><b>OIDC</b> when {@code OIDC_ISSUER} is set: authorization code + PKCE against the
 *       provider found by discovery ({@link LazyOidcClientRegistrationRepository}).</li>
 *   <li><b>Local accounts</b> (username and password in {@code app_user}) when it is not, so a
 *       standalone install can sign in; next to OIDC only with {@code LOCAL_LOGIN_ENABLED=true}.</li>
 * </ul>
 *
 * <p>Access: {@code /actuator/health} and {@code /login} are open; labelers (and admins) may list jobs
 * and work tasks; everything else under {@code /api}, and the MCP endpoints, is
 * admin-only. Unauthenticated API/MCP calls get 401, browser navigation is sent to {@code /login}.
 */
@Configuration
@Profile("!debug")
@Import({SignInConfig.class, PasswordConfig.class})
public class OidcSecurityConfig {

    public static final String REGISTRATION_ID = "oidc";
    public static final String LOGIN_PATH = "/oauth2/authorization/" + REGISTRATION_ID;
    public static final String FORM_LOGIN_PATH = "/login";

    private static final Logger log = LoggerFactory.getLogger(OidcSecurityConfig.class);

    @Bean
    public SignInMode signInMode(Environment env, OidcProperties oidc) {
        oidc.validate();
        SignInMode mode = SignInMode.of(env);
        if (SignInMode.flagIgnored(env)) {
            log.warn("LOCAL_LOGIN_ENABLED is ignored: without OIDC_ISSUER this instance is standalone "
                    + "and always signs in with local accounts.");
        }
        log.info("sign-in modes: {}", mode.describe());
        return mode;
    }

    @Bean
    @Conditional(OidcEnabledCondition.class)
    public LazyOidcClientRegistrationRepository oidcClientRegistrationRepository(OidcProperties oidc) {
        oidc.validate();
        return new LazyOidcClientRegistrationRepository(oidc);
    }

    @Bean
    @Conditional(OidcEnabledCondition.class)
    public OidcSignInUserService oidcSignInUserService(AppUserRepository users, RoleMapper roles) {
        return new OidcSignInUserService(users, roles);
    }

    @Bean
    @Conditional(LocalLoginCondition.class)
    public LocalUserDetailsService localUserDetailsService(AppUserRepository users) {
        return new LocalUserDetailsService(users);
    }

    @Bean
    @Conditional(LocalLoginCondition.class)
    public LocalAdminBootstrap localAdminBootstrap(AppUserRepository users, PasswordEncoder encoder,
                                                   LocalLoginProperties props) {
        return new LocalAdminBootstrap(users, encoder, props);
    }

    static boolean bearerApiToken(jakarta.servlet.http.HttpServletRequest req) {
        String h = req.getHeader("Authorization");
        return h != null && h.regionMatches(true, 0, "Bearer " + ApiTokens.PREFIX, 0, 7 + ApiTokens.PREFIX.length());
    }

    /** Saves only GET page navigations to UI routes; no {@code ?continue} marker is added or required. */
    static org.springframework.security.web.savedrequest.RequestCache pageRequestCache(RequestMatcher api) {
        var cache = new org.springframework.security.web.savedrequest.HttpSessionRequestCache();
        cache.setMatchingRequestParameterName(null);
        RequestMatcher nonPage = new OrRequestMatcher(api,
                new AntPathRequestMatcher("/oauth2/**"), new AntPathRequestMatcher("/login/**"),
                new AntPathRequestMatcher("/logout"), new AntPathRequestMatcher("/actuator/**"),
                new AntPathRequestMatcher("/error"), new AntPathRequestMatcher("/favicon.ico"),
                new AntPathRequestMatcher("/assets/**"),
                r -> r.getHeader("X-Requested-With") != null);
        RequestMatcher get = new AntPathRequestMatcher("/**", "GET");
        RequestMatcher htmlAccepted = r -> {
            String a = r.getHeader("Accept");
            return a == null || a.contains("text/html") || a.contains("application/xhtml");
        };
        cache.setRequestMatcher(new org.springframework.security.web.util.matcher.AndRequestMatcher(
                get, new org.springframework.security.web.util.matcher.NegatedRequestMatcher(nonPage), htmlAccepted));
        return cache;
    }

    @Bean
    public SecurityFilterChain signInFilterChain(HttpSecurity http, SignInMode mode,
                                                 ObjectProvider<LazyOidcClientRegistrationRepository> repoProvider,
                                                 ObjectProvider<OidcSignInUserService> userServiceProvider,
                                                 ObjectProvider<LocalUserDetailsService> localUsersProvider,
                                                 PasswordEncoder encoder,
                                                 ObjectProvider<ApiTokens> apiTokens,
                                                 ObjectProvider<com.datalabel.repository.JobRepository> jobRepo,
                                                 ObjectProvider<AppUserRepository> userRepo) throws Exception {
        RequestMatcher mcp = new OrRequestMatcher(
                new AntPathRequestMatcher("/sse"), new AntPathRequestMatcher("/sse/**"),
                new AntPathRequestMatcher("/mcp"), new AntPathRequestMatcher("/mcp/**"));
        RequestMatcher api = new OrRequestMatcher(new AntPathRequestMatcher("/api/**"), mcp);

        // The SPA reads XSRF-TOKEN and sends it as X-XSRF-TOKEN (or _csrf on the
        // sign-out form). The token is loaded on every request so the cookie exists.
        CsrfTokenRequestAttributeHandler csrfHandler = new CsrfTokenRequestAttributeHandler();
        csrfHandler.setCsrfRequestAttributeName(null);

        // Only real page navigations may become the post-sign-in target; API, SSE, MCP, XHR/fetch and
        // non-GET requests are never saved (they get a 401 instead of being replayed after login).
        http.requestCache(rc -> rc.requestCache(pageRequestCache(api)));

        http
                .csrf(c -> c
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(csrfHandler)
                        // MCP clients can't fetch a CSRF token; the session cookie is
                        // SameSite=Lax and the endpoints are admin-only.
                        .ignoringRequestMatchers(mcp)
                        // Service callers authenticate with a bearer token, never a cookie, so there is
                        // nothing for a cross-site request to ride on. An invalid token is refused (401) anyway.
                        .ignoringRequestMatchers(OidcSecurityConfig::bearerApiToken))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/error").permitAll()
                        .requestMatchers(FORM_LOGIN_PATH).permitAll()
                        .requestMatchers("/api/me", "/api/auth/me").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/jobs").hasAnyRole("ADMIN", "WORKER")
                        .requestMatchers("/api/jobs/*/tasks/**").hasAnyRole("ADMIN", "WORKER")
                        .requestMatchers("/api/**").hasRole("ADMIN")
                        .requestMatchers(mcp).hasRole("ADMIN")
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e
                        .defaultAuthenticationEntryPointFor(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), api)
                        .defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint(FORM_LOGIN_PATH),
                                AntPathRequestMatcher.antMatcher("/**")))
                .httpBasic(c -> c.disable());

        // Bearer API tokens for service callers (read-only, one job each); see ApiTokenFilter.
        ApiTokens tokens = apiTokens.getIfAvailable();
        if (tokens != null) {
            http.addFilterBefore(new ApiTokenFilter(tokens, jobRepo.getIfAvailable(), userRepo.getIfAvailable()),
                    org.springframework.security.web.authentication.AnonymousAuthenticationFilter.class);
        }

        if (mode.oidc()) {
            LazyOidcClientRegistrationRepository repo = repoProvider.getObject();
            OidcSignInUserService userService = userServiceProvider.getObject();
            http.oauth2Login(o -> o
                    .loginPage(FORM_LOGIN_PATH)
                    .authorizationEndpoint(ae -> ae.authorizationRequestResolver(
                            new PortFollowingAuthorizationRequestResolver(repo)))
                    .userInfoEndpoint(u -> u.oidcUserService(userService))
                    .defaultSuccessUrl("/", false)
                    .failureHandler(new OidcFailureHandler()));
            http.addFilterBefore(new ProviderUnavailableFilter(repo), OAuth2AuthorizationRequestRedirectFilter.class);
        }

        if (mode.local()) {
            DaoAuthenticationProvider dao = new DaoAuthenticationProvider();
            dao.setUserDetailsService(localUsersProvider.getObject());
            dao.setPasswordEncoder(encoder);
            SavedRequestAwareAuthenticationSuccessHandler success = new SavedRequestAwareAuthenticationSuccessHandler();
            success.setDefaultTargetUrl("/");
            http.authenticationProvider(dao).formLogin(f -> f
                    .loginPage(FORM_LOGIN_PATH)
                    .loginProcessingUrl(FORM_LOGIN_PATH)
                    .successHandler((req, res, auth) -> {
                        SignInLog.ok("local", null, auth.getName(), isAdmin(auth) ? "ADMIN" : "WORKER");
                        success.onAuthenticationSuccess(req, res, auth);
                    })
                    .failureHandler((req, res, ex) -> {
                        SignInLog.refused("local", "bad_credentials", null, req.getParameter("username"));
                        res.sendRedirect(req.getContextPath() + FORM_LOGIN_PATH + "?error");
                    }));
        } else {
            http.formLogin(c -> c.disable());
        }

        SimpleUrlLogoutSuccessHandler plain = new SimpleUrlLogoutSuccessHandler();
        plain.setDefaultTargetUrl("/");
        LogoutSuccessHandler logout = (req, res, auth) -> {
            // Provider sign-out only for a provider session; the handler needs the discovered registration.
            LazyOidcClientRegistrationRepository repo = repoProvider.getIfAvailable();
            if (repo != null && auth != null && auth.getPrincipal() instanceof OidcUser) {
                new PortFollowingLogoutSuccessHandler(repo).onLogoutSuccess(req, res, auth);
            } else {
                plain.onLogoutSuccess(req, res, auth);
            }
        };
        return http.logout(l -> l.logoutUrl("/logout").logoutSuccessHandler(logout)).build();
    }

    private static boolean isAdmin(Authentication auth) {
        return auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
