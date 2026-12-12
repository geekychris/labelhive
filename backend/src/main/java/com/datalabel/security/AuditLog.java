package com.datalabel.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Audit lines for account API tokens, {@code key=value}. Never the token or its hash; values are stripped of
 * control characters and truncated so a request path cannot forge a line.
 */
public final class AuditLog {
    public static final String LOGGER = "com.datalabel.audit";
    private static final Logger log = LoggerFactory.getLogger(LOGGER);

    private AuditLog() {}

    public static void tokenCreated(Long id, String scope, Long owner, Long actor, String expiresAt) {
        log.info("audit token created id={} scope={} owner={} actor={} expires={}", id, clean(scope), owner, actor, clean(expiresAt));
    }

    public static void tokenRevoked(Long id, String scope, Long owner, Long actor) {
        log.info("audit token revoked id={} scope={} owner={} actor={}", id, clean(scope), owner, actor);
    }

    /** reason: invalid, revoked, expired or owner_missing. */
    public static void tokenRefused(String reason, Long tokenId) {
        log.warn("audit token refused reason={} id={}", clean(reason), tokenId);
    }

    public static void tokenDenied(Long tokenId, String scope, String method, String path) {
        log.warn("audit token denied id={} scope={} method={} path={}", tokenId, clean(scope), clean(method), clean(path));
    }

    static String clean(String s) { return SignInLog.clean(s); }
}
