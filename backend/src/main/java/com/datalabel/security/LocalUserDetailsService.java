package com.datalabel.security;

import com.datalabel.domain.AppUser;
import com.datalabel.repository.AppUserRepository;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/**
 * Local accounts: {@code app_user} rows that hold a password hash and a role. Rows made by an
 * OIDC sign-in ({@code !oidc} placeholder) and rows without a role cannot sign in here.
 * Only exists when local sign-in is on ({@link LocalLoginCondition}).
 */
public class LocalUserDetailsService implements UserDetailsService {

    private final AppUserRepository users;

    public LocalUserDetailsService(AppUserRepository users) { this.users = users; }

    /** Whether the row is a local account that may sign in with a password. */
    public static boolean loginable(AppUser u) {
        String h = u.getPasswordHash();
        return h != null && !h.isBlank() && !h.startsWith("!") && u.getRole() != null;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        AppUser u = username == null ? null : users.findByUsername(username).orElse(null);
        if (u == null || !loginable(u)) throw new UsernameNotFoundException("no local account");
        return User.withUsername(u.getUsername()).password(u.getPasswordHash())
                .authorities(RoleMapper.authoritiesFor(u.getRole())).build();
    }
}
