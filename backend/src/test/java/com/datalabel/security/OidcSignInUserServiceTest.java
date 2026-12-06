package com.datalabel.security;

import com.datalabel.domain.AppUser;
import com.datalabel.domain.Role;
import com.datalabel.repository.AppUserRepository;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OidcSignInUserServiceTest {

    private AppUserRepository users;
    private OidcSignInUserService service;
    private ListAppender<ILoggingEvent> lines;

    @AfterEach void detach() { ((Logger) LoggerFactory.getLogger(SignInLog.LOGGER)).detachAppender(lines); }

    private List<String> logged() { return lines.list.stream().map(ILoggingEvent::getFormattedMessage).toList(); }

    @BeforeEach void setup() {
        users = mock(AppUserRepository.class);
        when(users.save(any(AppUser.class))).thenAnswer(inv -> {
            AppUser u = inv.getArgument(0);
            if (u.getId() == null) u.setId(7L);
            return u;
        });
        when(users.findByOidcSubject(any())).thenReturn(Optional.empty());
        when(users.findByUsername(any())).thenReturn(Optional.empty());
        service = new OidcSignInUserService(users, new RoleMapper());
        Logger l = (Logger) LoggerFactory.getLogger(SignInLog.LOGGER);
        lines = new ListAppender<>();
        lines.start();
        l.addAppender(lines);
    }

    static OidcUser token(String sub, String username, Object roles) {
        var b = OidcIdToken.withTokenValue("t").issuer("https://auth.example.com").subject(sub)
                .audience(List.of("labelhive")).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300))
                .claim("preferred_username", username).claim("name", "Alice A");
        if (roles != null) b.claim("roles", roles);
        return new DefaultOidcUser(List.of(new SimpleGrantedAuthority("OIDC_USER")), b.build(), "preferred_username");
    }

    private static List<String> names(OidcUser u) {
        return u.getAuthorities().stream().map(GrantedAuthority::getAuthority).sorted().toList();
    }

    @Test void labelerSignInCreatesAWorkerRecordKeyedBySub() {
        OidcUser p = service.toPrincipal(token("pau_1", "alice", List.of("labeler")));

        assertThat(p.getName()).isEqualTo("alice");
        assertThat(names(p)).containsExactly("OIDC_USER", "ROLE_LABELER", "ROLE_WORKER");
        verify(users).save(argThat(u -> u.getUsername().equals("alice") && u.getOidcSubject().equals("pau_1")
                && u.getRole() == Role.WORKER && "!oidc".equals(u.getPasswordHash())));
    }

    @Test void adminSignInGetsAdmin() {
        OidcUser p = service.toPrincipal(token("pau_2", "chris", List.of("admin")));
        assertThat(names(p)).contains("ROLE_ADMIN");
        verify(users).save(argThat(u -> u.getRole() == Role.ADMIN));
    }

    @Test void noKnownRoleIsRefused() {
        assertThatThrownBy(() -> service.toPrincipal(token("pau_3", "eve", List.of("requester"))))
                .isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(e -> assertThat(((OAuth2AuthenticationException) e).getError().getErrorCode())
                        .isEqualTo(OidcSignInUserService.NO_ROLE));
        assertThatThrownBy(() -> service.toPrincipal(token("pau_3", "eve", null)))
                .isInstanceOf(OAuth2AuthenticationException.class);
        verify(users, never()).save(any());
        assertThat(logged()).containsExactly(
                "signin refused mode=oidc reason=no_role sub=pau_3 user=eve",
                "signin refused mode=oidc reason=no_role sub=pau_3 user=eve");
    }

    @Test void existingUserFollowsUsernameAndRoleChanges() {
        AppUser existing = AppUser.builder().id(5L).username("alice").oidcSubject("pau_1")
                .passwordHash("!oidc").role(Role.ADMIN).build();
        when(users.findByOidcSubject("pau_1")).thenReturn(Optional.of(existing));

        service.toPrincipal(token("pau_1", "alice2", List.of("labeler")));

        assertThat(existing.getUsername()).isEqualTo("alice2");
        assertThat(existing.getRole()).isEqualTo(Role.WORKER);
    }

    @Test void anUnlinkedRecordMadeByAnEarlierOidcSignInIsAdopted() {
        AppUser unlinked = AppUser.builder().id(3L).username("bob").passwordHash("!oidc").role(Role.WORKER).build();
        when(users.findByUsername("bob")).thenReturn(Optional.of(unlinked));

        service.toPrincipal(token("pau_9", "bob", List.of("labeler")));

        assertThat(unlinked.getOidcSubject()).isEqualTo("pau_9");
    }

    @Test void aLocalPasswordAccountIsNeverAdopted() {
        AppUser local = AppUser.builder().id(3L).username("bob").passwordHash("$2a$10$abcdef").role(Role.ADMIN).build();
        when(users.findByUsername("bob")).thenReturn(Optional.of(local));

        assertThatThrownBy(() -> service.toPrincipal(token("pau_9", "bob", List.of("labeler"))))
                .isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(e -> assertThat(((OAuth2AuthenticationException) e).getError().getErrorCode())
                        .isEqualTo(OidcSignInUserService.USERNAME_CONFLICT));
        assertThat(local.getOidcSubject()).isNull();
        assertThat(local.getRole()).isEqualTo(Role.ADMIN);
        verify(users, never()).save(any());
        assertThat(logged()).containsExactly("signin refused mode=oidc reason=username_conflict sub=pau_9 user=bob");
    }

    @Test void eachSignInLogsOneLineWithoutTokens() {
        service.toPrincipal(token("pau_1", "alice", List.of("labeler")));
        assertThat(logged()).containsExactly("signin ok mode=oidc sub=pau_1 user=alice role=WORKER");
        assertThat(logged().get(0)).doesNotContain("id-token").doesNotContain("t=");
    }

    @Test void aMappedProviderRoleSignsIn() {
        service = new OidcSignInUserService(users, new RoleMapper("roles", "site-admin=admin"));
        OidcUser p = service.toPrincipal(token("pau_5", "dana", List.of("site-admin")));
        assertThat(names(p)).contains("ROLE_ADMIN");
        assertThatThrownBy(() -> service.toPrincipal(token("pau_6", "eve", List.of("admin"))))
                .isInstanceOf(OAuth2AuthenticationException.class);
    }

    @Test void logValuesCannotForgeLines() {
        service.toPrincipal(token("pau_1", "al\nsignin ok", List.of("labeler")));
        assertThat(logged()).hasSize(1);
        assertThat(logged().get(0)).doesNotContain("\n");
    }

    @Test void aUsernameLinkedToAnotherSubjectIsRefused() {
        AppUser other = AppUser.builder().id(3L).username("bob").oidcSubject("pau_other")
                .passwordHash("!oidc").role(Role.WORKER).build();
        when(users.findByUsername("bob")).thenReturn(Optional.of(other));

        assertThatThrownBy(() -> service.toPrincipal(token("pau_9", "bob", List.of("labeler"))))
                .isInstanceOf(OAuth2AuthenticationException.class);
        assertThat(logged()).containsExactly("signin refused mode=oidc reason=username_conflict sub=pau_9 user=bob");
    }

    @Test void claimsAreKept() {
        OidcUser p = service.toPrincipal(token("pau_1", "alice", List.of("labeler")));
        assertThat(p.getSubject()).isEqualTo("pau_1");
        assertThat(p.getClaims()).containsEntry("roles", List.of("labeler"));
        assertThat(Map.copyOf(p.getClaims())).containsKey("name");
    }
}
