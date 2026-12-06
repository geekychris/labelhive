package com.datalabel.security;

import com.datalabel.domain.Role;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoleMapperTest {

    private final RoleMapper defaults = new RoleMapper();

    private static List<String> names(java.util.Collection<? extends GrantedAuthority> a) {
        return a.stream().map(GrantedAuthority::getAuthority).sorted().toList();
    }

    @Test void labelerMapsToLabelerAndWorker() {
        List<String> roles = defaults.knownRoles(List.of("labeler"));
        assertThat(roles).containsExactly("labeler");
        assertThat(names(RoleMapper.authorities(roles))).containsExactly("ROLE_LABELER", "ROLE_WORKER");
        assertThat(RoleMapper.appRole(roles)).isEqualTo(Role.WORKER);
    }

    @Test void adminMapsToAdminAndMayLabel() {
        List<String> roles = defaults.knownRoles(List.of("admin"));
        assertThat(names(RoleMapper.authorities(roles))).containsExactly("ROLE_ADMIN", "ROLE_WORKER");
        assertThat(RoleMapper.appRole(roles)).isEqualTo(Role.ADMIN);
    }

    @Test void bothRolesGiveAdmin() {
        List<String> roles = defaults.knownRoles(List.of("labeler", "ADMIN"));
        assertThat(roles).containsExactly("admin", "labeler");
        assertThat(names(RoleMapper.authorities(roles))).containsExactly("ROLE_ADMIN", "ROLE_LABELER", "ROLE_WORKER");
        assertThat(RoleMapper.appRole(roles)).isEqualTo(Role.ADMIN);
    }

    @Test void unknownOrMissingRolesAreIgnored() {
        assertThat(defaults.knownRoles(List.of("requester", "owner"))).isEmpty();
        assertThat(defaults.knownRoles(null)).isEmpty();
        assertThat(defaults.knownRoles(42)).isEmpty();
        assertThat(RoleMapper.appRole(List.of())).isNull();
        assertThat(RoleMapper.authorities(List.of())).isEmpty();
    }

    @Test void aSpaceOrCommaSeparatedStringIsAccepted() {
        assertThat(defaults.knownRoles("labeler admin")).containsExactly("admin", "labeler");
        assertThat(defaults.knownRoles("labeler,x")).containsExactly("labeler");
    }

    @Test void aCustomMapRenamesProviderRoles() {
        RoleMapper m = new RoleMapper("roles", "site-admin=admin, Annotator=labeler");
        assertThat(m.knownRoles(List.of("SITE-ADMIN"))).containsExactly("admin");
        assertThat(m.knownRoles(List.of("annotator"))).containsExactly("labeler");
        assertThat(m.knownRoles(List.of("site-admin", "annotator"))).containsExactly("admin", "labeler");
    }

    @Test void onceAMapIsSetPlainAdminIsNotGranted() {
        RoleMapper m = new RoleMapper("roles", "annotator=labeler");
        assertThat(m.knownRoles(List.of("admin"))).isEmpty();
        assertThat(m.knownRoles(List.of("admin", "annotator"))).containsExactly("labeler");
    }

    @Test void aCustomClaimNameIsRead() {
        RoleMapper m = new RoleMapper("groups", "");
        assertThat(m.rolesFrom(Map.of("groups", List.of("labeler")))).containsExactly("labeler");
        assertThat(m.rolesFrom(Map.of("roles", List.of("admin")))).isEmpty();
    }

    @Test void aDottedClaimPathIsWalked() {
        RoleMapper m = new RoleMapper("realm_access.roles", "");
        Map<String, Object> claims = Map.of("realm_access", Map.of("roles", List.of("admin", "x")));
        assertThat(m.rolesFrom(claims)).containsExactly("admin");
        assertThat(m.rolesFrom(Map.of("realm_access", "nope"))).isEmpty();
        assertThat(m.rolesFrom(Map.of())).isEmpty();
    }

    @Test void aLiteralKeyWithDotsWinsOverAPath() {
        RoleMapper m = new RoleMapper("https://example.com/roles", "");
        assertThat(m.rolesFrom(Map.of("https://example.com/roles", List.of("labeler")))).containsExactly("labeler");
    }

    @Test void badMapEntriesFailAndNameTheSetting() {
        for (String bad : new String[]{"admin", "admin=root", "=admin", "a=admin,b"}) {
            assertThatThrownBy(() -> new RoleMapper("roles", bad))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("OIDC_ROLE_MAP");
        }
    }

    @Test void storedRolesMapBackToAuthorities() {
        assertThat(names(RoleMapper.authoritiesFor(Role.ADMIN))).containsExactly("ROLE_ADMIN", "ROLE_WORKER");
        assertThat(names(RoleMapper.authoritiesFor(Role.WORKER))).containsExactly("ROLE_LABELER", "ROLE_WORKER");
        assertThat(RoleMapper.authoritiesFor(null)).isEmpty();
    }
}
