package com.datalabel.security;

import com.datalabel.domain.ApiToken;
import com.datalabel.domain.ApiTokenScope;
import com.datalabel.repository.ApiTokenRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/** Issues, looks up and revokes API tokens. The plaintext is returned once, at issue, and never stored. */
@Service
public class ApiTokens {
    public static final String PREFIX = "lh_";
    private static final SecureRandom RNG = new SecureRandom();

    private final ApiTokenRepository repo;

    private final Clock clock;

    @Autowired
    public ApiTokens(ApiTokenRepository repo) { this(repo, Clock.systemUTC()); }

    public ApiTokens(ApiTokenRepository repo, Clock clock) { this.repo = repo; this.clock = clock; }

    public static String hash(String plaintext) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Creates a token for the job; returns the saved record and the plaintext (shown once). */
    public record Issued(ApiToken token, String plaintext) {}

    public Issued issue(String name, Long jobId) { return issue(name, jobId, ApiTokenScope.JOB_READ); }

    /** A SERVICE token has no job (it creates its own); a JOB_READ token needs one. */
    public Issued issue(String name, Long jobId, ApiTokenScope scope) { return issue(name, jobId, scope, false); }

    /** As above; {@code includeWorkerIdentity} lets the token read real worker identities in the results feed. */
    public Issued issue(String name, Long jobId, ApiTokenScope scope, boolean includeWorkerIdentity) {
        if (scope == ApiTokenScope.SERVICE && jobId != null) throw new IllegalArgumentException("a service token has no job");
        if (scope == ApiTokenScope.JOB_READ && jobId == null) throw new IllegalArgumentException("a job token needs a job");
        if (scope != null && scope.isAccount()) throw new IllegalArgumentException("use issueAccount for an account token");
        String plaintext = newPlaintext();
        ApiToken t = repo.save(ApiToken.builder().name(name).jobId(jobId).scope(scope).includeWorkerIdentity(includeWorkerIdentity)
                .tokenHash(hash(plaintext)).build());
        return new Issued(t, plaintext);
    }

    private static String newPlaintext() {
        byte[] raw = new byte[32];
        RNG.nextBytes(raw);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    /** Creates an account token ({@code READ_ONLY} or {@code READ_WRITE}) acting as {@code ownerUserId}; expires after {@code lifetime}. */
    public Issued issueAccount(String name, ApiTokenScope scope, Long ownerUserId, Long createdByUserId,
                               Duration lifetime, boolean includeWorkerIdentity) {
        if (scope == null || !scope.isAccount()) throw new IllegalArgumentException("scope must be READ_ONLY or READ_WRITE");
        if (ownerUserId == null) throw new IllegalArgumentException("an account token needs an owner");
        String plaintext = newPlaintext();
        ApiToken t = repo.save(ApiToken.builder().name(name).scope(scope).ownerUserId(ownerUserId)
                .createdByUserId(createdByUserId).includeWorkerIdentity(includeWorkerIdentity)
                .expiresAt(lifetime == null ? null : clock.instant().plus(lifetime))
                .tokenHash(hash(plaintext)).build());
        return new Issued(t, plaintext);
    }

    /** The token for this plaintext if it is neither revoked nor expired. */
    public Optional<ApiToken> authenticate(String plaintext) {
        return find(plaintext).filter(t -> !t.isRevoked() && !expired(t));
    }

    /** The stored token for this plaintext whatever its state (for the refusal reason); empty for a malformed value. */
    public Optional<ApiToken> find(String plaintext) {
        if (plaintext == null || !plaintext.startsWith(PREFIX)) return Optional.empty();
        return repo.findByTokenHash(hash(plaintext));
    }

    public boolean expired(ApiToken t) {
        return t.getExpiresAt() != null && !t.getExpiresAt().isAfter(clock.instant());
    }

    public boolean revoke(Long id) { return revoke(id, null); }

    /** Revokes (idempotent: a second call keeps the first revocation time and actor). */
    public boolean revoke(Long id, Long byUserId) {
        return repo.findById(id).map(t -> {
            if (t.getRevokedAt() == null) {
                t.setRevokedAt(clock.instant());
                t.setRevokedByUserId(byUserId);
                repo.save(t);
            }
            return true;
        }).orElse(false);
    }
}
