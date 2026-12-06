package com.datalabel.security;

import com.datalabel.domain.AppUser;
import com.datalabel.domain.Role;
import com.datalabel.repository.AppUserRepository;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns the verified ID token into the session principal: maps the role claim through
 * {@link RoleMapper} (refusing a sign-in without a mapped role), and creates or updates the
 * app-side {@link AppUser} keyed by {@code sub} (username = {@code preferred_username}).
 * Logs one line for each sign-in and each refusal it decides ({@link SignInLog}).
 */
public class OidcSignInUserService extends OidcUserService {

    public static final String NO_ROLE = "no_role";
    public static final String USERNAME_CONFLICT = "username_conflict";
    static final String OIDC_PASSWORD_PLACEHOLDER = "!oidc";

    private final AppUserRepository users;
    private final RoleMapper roles;

    public OidcSignInUserService(AppUserRepository users, RoleMapper roles) {
        this.users = users;
        this.roles = roles;
    }

    /** True for the error codes this service raises (and has already logged). */
    public static boolean isOwnCode(String code) {
        return NO_ROLE.equals(code) || USERNAME_CONFLICT.equals(code);
    }

    @Override
    public OidcUser loadUser(OidcUserRequest req) throws OAuth2AuthenticationException {
        OidcUser base = super.loadUser(req);
        return toPrincipal(base);
    }

    OidcUser toPrincipal(OidcUser base) {
        String username = base.getPreferredUsername();
        if (username == null || username.isBlank()) username = base.getSubject();
        List<String> granted = roles.rolesFrom(base.getClaims());
        if (granted.isEmpty()) {
            SignInLog.refused("oidc", NO_ROLE, base.getSubject(), username);
            throw new OAuth2AuthenticationException(new OAuth2Error(NO_ROLE,
                    "No LabelHive role (admin or labeler) for this account", null));
        }
        Role appRole = RoleMapper.appRole(granted);
        try {
            provision(base.getSubject(), username, appRole);
        } catch (OAuth2AuthenticationException e) {
            SignInLog.refused("oidc", e.getError().getErrorCode(), base.getSubject(), username);
            throw e;
        }

        Set<GrantedAuthority> authorities = new LinkedHashSet<>(base.getAuthorities());
        authorities.addAll(RoleMapper.authorities(granted));
        String nameAttr = base.getPreferredUsername() != null ? "preferred_username" : "sub";
        SignInLog.ok("oidc", base.getSubject(), username, appRole.name());
        return new DefaultOidcUser(authorities, base.getIdToken(), base.getUserInfo(), nameAttr);
    }

    /**
     * Find the user by {@code sub}, else adopt an unlinked record of the same username that was
     * itself made by an OIDC sign-in, else create one. A record with a local password is never
     * adopted: an identity at the provider must not take over a local account.
     */
    AppUser provision(String subject, String username, Role role) {
        AppUser u = users.findByOidcSubject(subject).orElse(null);
        if (u == null) {
            u = users.findByUsername(username).orElse(null);
            if (u != null && (u.getOidcSubject() != null && !u.getOidcSubject().equals(subject)
                    || !OIDC_PASSWORD_PLACEHOLDER.equals(u.getPasswordHash()))) {
                throw conflict(username);
            }
            if (u == null) {
                u = AppUser.builder().username(username).passwordHash(OIDC_PASSWORD_PLACEHOLDER).build();
            }
            u.setOidcSubject(subject);
        } else if (!username.equals(u.getUsername())) {
            AppUser other = users.findByUsername(username).orElse(null);
            if (other != null && !other.getId().equals(u.getId())) throw conflict(username);
            u.setUsername(username);
        }
        u.setRole(role);   // the provider is authoritative for roles
        return users.save(u);
    }

    private static OAuth2AuthenticationException conflict(String username) {
        return new OAuth2AuthenticationException(new OAuth2Error(USERNAME_CONFLICT,
                "Username " + username + " belongs to another account", null));
    }
}
