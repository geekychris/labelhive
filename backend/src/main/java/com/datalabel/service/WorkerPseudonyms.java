package com.datalabel.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Opaque, stable per-job worker pseudonyms for the results feed:
 * {@code hex(HMAC-SHA256(secret, jobId + ":" + userId))[0..16)}. Same worker + job: same value forever; the same worker
 * in another job: unrelated value, so callers cannot link a worker across jobs. The secret is
 * {@code datalabel.feed.pseudonym-secret} (env {@code LABELHIVE_FEED_SECRET}); when blank, one is generated on first
 * use and kept in {@code server_secret} so every replica and restart agrees. Never logged.
 */
@Component
public class WorkerPseudonyms {
    static final String SECRET_NAME = "feed_pseudonym";
    static final int LENGTH = 16;

    private final String configured;
    private final JdbcTemplate jdbc;
    private volatile byte[] key;

    public WorkerPseudonyms(@Value("${datalabel.feed.pseudonym-secret:}") String configured, JdbcTemplate jdbc) {
        this.configured = configured == null ? "" : configured.trim();
        this.jdbc = jdbc;
    }

    /** For tests and callers that hold the secret already. */
    public static String pseudonym(byte[] secret, Long jobId, Long userId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] out = mac.doFinal((jobId + ":" + userId).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(out).substring(0, LENGTH);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public String of(Long jobId, Long userId) { return pseudonym(key(), jobId, userId); }

    private byte[] key() {
        byte[] k = key;
        if (k != null) return k;
        synchronized (this) {
            if (key == null) key = (configured.isEmpty() ? persisted() : configured).getBytes(StandardCharsets.UTF_8);
            return key;
        }
    }

    private String persisted() {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        jdbc.update("insert into server_secret (name, value) values (?, ?) on conflict (name) do nothing",
                SECRET_NAME, HexFormat.of().formatHex(raw));
        return jdbc.queryForObject("select value from server_secret where name = ?", String.class, SECRET_NAME);
    }
}
