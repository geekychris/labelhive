package com.datalabel.domain;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/** A bearer token for service callers. Only the SHA-256 hash is stored; scoped to one job, read-only. */
@Entity
@Table(name = "api_token")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ApiToken {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(name = "job_id", nullable = false)
    private Long jobId;

    @Column(name = "created_at", nullable = false, updatable = false, insertable = false)
    private Instant createdAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    public boolean isRevoked() { return revokedAt != null; }
}
