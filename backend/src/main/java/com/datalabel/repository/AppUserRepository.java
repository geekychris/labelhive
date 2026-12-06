package com.datalabel.repository;

import com.datalabel.domain.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByUsername(String username);
    Optional<AppUser> findByOidcSubject(String oidcSubject);

    /** True when some account holds a real password hash (not the {@code !oidc} placeholder). */
    @Query("select count(u) > 0 from AppUser u where u.passwordHash not like concat(:prefix, '%') and u.role is not null")
    boolean existsByPasswordHashNotStartingWith(@Param("prefix") String prefix);
}
