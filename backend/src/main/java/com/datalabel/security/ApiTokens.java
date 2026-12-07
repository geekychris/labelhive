package com.datalabel.security;

import com.datalabel.domain.ApiToken;
import com.datalabel.repository.ApiTokenRepository;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

/** Issues, looks up and revokes API tokens. The plaintext is returned once, at issue, and never stored. */
@Service
public class ApiTokens {
    public static final String PREFIX = "lh_";
    private static final SecureRandom RNG = new SecureRandom();

    private final ApiTokenRepository repo;

    public ApiTokens(ApiTokenRepository repo) { this.repo = repo; }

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

    public Issued issue(String name, Long jobId) {
        byte[] raw = new byte[32];
        RNG.nextBytes(raw);
        String plaintext = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        ApiToken t = repo.save(ApiToken.builder().name(name).jobId(jobId).tokenHash(hash(plaintext)).build());
        return new Issued(t, plaintext);
    }

    /** The active (not revoked) token for this plaintext, if any. */
    public Optional<ApiToken> authenticate(String plaintext) {
        if (plaintext == null || !plaintext.startsWith(PREFIX)) return Optional.empty();
        return repo.findByTokenHash(hash(plaintext)).filter(t -> !t.isRevoked());
    }

    public boolean revoke(Long id) {
        return repo.findById(id).map(t -> {
            if (t.getRevokedAt() == null) { t.setRevokedAt(java.time.Instant.now()); repo.save(t); }
            return true;
        }).orElse(false);
    }
}
