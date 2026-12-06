package com.datalabel.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One line per sign-in and per refusal, {@code key=value}, never a token or a password.
 * Values are stripped of control characters and truncated so a name cannot forge a line.
 */
public final class SignInLog {

    public static final String LOGGER = "com.datalabel.signin";
    private static final Logger log = LoggerFactory.getLogger(LOGGER);

    private SignInLog() {}

    public static void ok(String mode, String sub, String user, String role) {
        log.info("signin ok mode={} sub={} user={} role={}", mode, clean(sub), clean(user), clean(role));
    }

    public static void refused(String mode, String reason, String sub, String user) {
        log.warn("signin refused mode={} reason={} sub={} user={}", mode, clean(reason), clean(sub), clean(user));
    }

    public static void unavailable(String reason) {
        log.warn("signin unavailable reason={}", clean(reason));
    }

    static String clean(String s) {
        if (s == null || s.isEmpty()) return "-";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < 128; i++) {
            char c = s.charAt(i);
            b.append(Character.isISOControl(c) || Character.isWhitespace(c) ? '_' : c);
        }
        return b.toString();
    }
}
