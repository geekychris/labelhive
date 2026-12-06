package com.datalabel.security;

import org.springframework.core.env.Environment;

/**
 * Which sign-ins this instance offers, computed once from the settings.
 * <ul>
 *   <li>{@code oidc}: {@code OIDC_ISSUER} is set.</li>
 *   <li>{@code local}: standalone (no issuer), or {@code LOCAL_LOGIN_ENABLED=true} next to OIDC.</li>
 * </ul>
 * {@code LOCAL_LOGIN_ENABLED} has no effect without an issuer: a standalone instance can always sign in.
 */
public record SignInMode(boolean oidc, boolean local) {

    public static SignInMode of(String issuer, String localLoginFlag) {
        boolean oidc = issuer != null && !issuer.isBlank();
        boolean flag = localLoginFlag != null && localLoginFlag.trim().equalsIgnoreCase("true");
        return new SignInMode(oidc, !oidc || flag);
    }

    public static SignInMode of(Environment env) {
        return of(env.getProperty("datalabel.oidc.issuer", ""), env.getProperty("datalabel.local-login.enabled", ""));
    }

    /** True when the flag was set to false without an issuer (it cannot turn standalone sign-in off). */
    public static boolean flagIgnored(Environment env) {
        String f = env.getProperty("datalabel.local-login.enabled", "");
        return !of(env).oidc() && !f.isBlank() && !f.trim().equalsIgnoreCase("true");
    }

    public String describe() { return (oidc ? "oidc" : "") + (oidc && local ? "+" : "") + (local ? "local" : ""); }
}
