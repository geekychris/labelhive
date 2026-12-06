package com.datalabel.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Sign-in settings (prefix {@code datalabel.oidc}, bound from the environment in
 * {@code application.yml}). There are no site defaults: an empty issuer means OIDC is off.
 */
@ConfigurationProperties(prefix = "datalabel.oidc")
public class OidcProperties {

    /** OIDC_ISSUER; empty = OIDC off (standalone). */
    private String issuer = "";
    /** OIDC_BACKCHANNEL_URL: base for server-to-server calls (token, JWKS); empty = the issuer. */
    private String backchannelUrl = "";
    /** OIDC_CLIENT_ID. */
    private String clientId = "";
    /** OIDC_CLIENT_SECRET. */
    private String clientSecret = "";
    /** OIDC_CLIENT_SECRET_FILE: a mounted file holding the secret; wins over the plain value. */
    private String clientSecretFile = "";
    /** OIDC_SCOPES, space or comma separated; {@code openid} is always included. */
    private String scopes = "openid profile email";
    /** OIDC_ROLE_CLAIM: the ID token claim holding the roles; a dotted path is allowed. */
    private String roleClaim = "roles";
    /** OIDC_ROLE_MAP: {@code providerRole=appRole,...}; empty = {@code admin=admin,labeler=labeler}. */
    private String roleMap = "";

    public boolean enabled() { return !blank(issuer); }

    public static String trimSlash(String s) {
        String t = s == null ? "" : s.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }

    /** The configured secret: the file's content (trailing whitespace trimmed) when a file is set. */
    public String resolvedClientSecret() {
        if (!blank(clientSecretFile)) {
            try {
                return Files.readString(Path.of(clientSecretFile.trim()), StandardCharsets.UTF_8).strip();
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException("OIDC_CLIENT_SECRET_FILE " + clientSecretFile + " cannot be read", e);
            }
        }
        return clientSecret == null ? "" : clientSecret.strip();
    }

    /** The requested scopes, always including {@code openid}, in order. */
    public Set<String> scopeSet() {
        Set<String> out = new LinkedHashSet<>();
        out.add("openid");
        if (scopes != null) {
            for (String s : scopes.trim().split("[\\s,]+")) if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    /** Throws when OIDC is on but the client is not fully configured. */
    public void validate() {
        if (!enabled()) return;
        if (blank(clientId)) {
            throw new IllegalStateException("OIDC_CLIENT_ID is required when OIDC_ISSUER is set.");
        }
        if (blank(resolvedClientSecret())) {
            throw new IllegalStateException(
                    "OIDC_CLIENT_SECRET (or OIDC_CLIENT_SECRET_FILE) is required when OIDC_ISSUER is set.");
        }
    }

    static boolean blank(String s) { return s == null || s.isBlank(); }

    public String getIssuer() { return issuer; }
    public void setIssuer(String v) { this.issuer = v == null ? "" : v.trim(); }
    public String getBackchannelUrl() { return backchannelUrl; }
    public void setBackchannelUrl(String v) { this.backchannelUrl = v == null ? "" : v.trim(); }
    public String getClientId() { return clientId; }
    public void setClientId(String v) { this.clientId = v == null ? "" : v.trim(); }
    public String getClientSecret() { return clientSecret; }
    public void setClientSecret(String v) { this.clientSecret = v == null ? "" : v; }
    public String getClientSecretFile() { return clientSecretFile; }
    public void setClientSecretFile(String v) { this.clientSecretFile = v == null ? "" : v; }
    public String getScopes() { return scopes; }
    public void setScopes(String v) { this.scopes = blank(v) ? "openid profile email" : v; }
    public String getRoleClaim() { return roleClaim; }
    public void setRoleClaim(String v) { this.roleClaim = blank(v) ? "roles" : v.trim(); }
    public String getRoleMap() { return roleMap; }
    public void setRoleMap(String v) { this.roleMap = v == null ? "" : v; }
}
