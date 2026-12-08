package com.datalabel.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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

    /**
     * Runs on its own autocommit connection, never the caller's: the feed is a read-only transaction, and an INSERT
     * there fails on Postgres. A concurrent replica losing the race is fine ("do nothing" then re-read).
     */
    private String persisted() {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        DataSource ds = jdbc.getDataSource();
        if (ds == null) throw new IllegalStateException("no DataSource for the feed pseudonym secret");
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(true);
            try (PreparedStatement ins = c.prepareStatement(
                    "insert into server_secret (name, value) values (?, ?) on conflict (name) do nothing")) {
                ins.setString(1, SECRET_NAME);
                ins.setString(2, HexFormat.of().formatHex(raw));
                ins.executeUpdate();
            }
            try (PreparedStatement sel = c.prepareStatement("select value from server_secret where name = ?")) {
                sel.setString(1, SECRET_NAME);
                try (ResultSet rs = sel.executeQuery()) {
                    if (!rs.next()) throw new IllegalStateException("feed pseudonym secret missing");
                    return rs.getString(1);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot load the feed pseudonym secret", e);
        }
    }
}
