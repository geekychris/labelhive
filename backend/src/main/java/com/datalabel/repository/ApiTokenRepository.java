package com.datalabel.repository;

import com.datalabel.domain.ApiToken;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ApiTokenRepository extends JpaRepository<ApiToken, Long> {
    Optional<ApiToken> findByTokenHash(String tokenHash);
    List<ApiToken> findByJobId(Long jobId);
    List<ApiToken> findByScope(com.datalabel.domain.ApiTokenScope scope);
    List<ApiToken> findByScopeIn(java.util.Collection<com.datalabel.domain.ApiTokenScope> scopes);
}
