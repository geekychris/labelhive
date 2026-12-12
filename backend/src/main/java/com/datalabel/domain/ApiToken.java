package com.datalabel.domain;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;

/** A bearer token for service callers. Only the SHA-256 hash is stored; JOB_READ tokens are scoped to one job and read-only; SERVICE tokens create and drive their own jobs. */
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

    /** The one job a {@code JOB_READ} token reads; null for a {@code SERVICE} token. */
    @Column(name = "job_id")
    private Long jobId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    @Builder.Default
    private ApiTokenScope scope = ApiTokenScope.JOB_READ;

    /**
     * Whether {@code /results?since=} rows carry the real worker identity (sub, username) instead of only the
     * opaque per-job pseudonym. Off by default; set explicitly when the caller must know who labelled what.
     */
    @Column(name = "include_worker_identity", nullable = false)
    private boolean includeWorkerIdentity;

    @Column(name = "created_at", nullable = false, updatable = false, insertable = false)
    private Instant createdAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    /** The user an account token ({@code READ_ONLY}, {@code READ_WRITE}) acts as; null for the other kinds. */
    @Column(name = "owner_user_id")
    private Long ownerUserId;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "revoked_by_user_id")
    private Long revokedByUserId;

    /** After this instant the token is refused (401); null never expires. */
    @Column(name = "expires_at")
    private Instant expiresAt;

    public boolean isService() { return scope == ApiTokenScope.SERVICE; }

    public boolean isAccount() { return scope != null && scope.isAccount(); }

    public boolean isRevoked() { return revokedAt != null; }
}
