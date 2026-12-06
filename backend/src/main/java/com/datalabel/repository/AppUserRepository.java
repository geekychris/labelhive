package com.datalabel.repository;

import com.datalabel.domain.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByUsername(String username);
    Optional<AppUser> findByOidcSubject(String oidcSubject);

    /** True when some account holds a real password hash (not the {@code !oidc} placeholder). */
    boolean existsByPasswordHashNotStartingWith(String prefix);
}
