package com.datalabel.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Local (username and password) accounts: {@code datalabel.local-login}. */
@ConfigurationProperties(prefix = "datalabel.local-login")
public class LocalLoginProperties {

    /** LOCAL_LOGIN_ENABLED: only meaningful when OIDC is on; standalone always has local accounts. */
    private String enabled = "";
    /** LOCAL_ADMIN_USERNAME: the first account created when none can sign in. */
    private String adminUsername = "admin";
    /** LOCAL_ADMIN_PASSWORD; unset = a random one is generated and logged once. */
    private String adminPassword = "";
    /** LOCAL_ADMIN_PASSWORD_FILE: wins over the plain value. */
    private String adminPasswordFile = "";

    public String resolvedAdminPassword() {
        if (!OidcProperties.blank(adminPasswordFile)) {
            try {
                return Files.readString(Path.of(adminPasswordFile.trim()), StandardCharsets.UTF_8).strip();
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException("LOCAL_ADMIN_PASSWORD_FILE " + adminPasswordFile + " cannot be read", e);
            }
        }
        return adminPassword == null ? "" : adminPassword;
    }

    public String getEnabled() { return enabled; }
    public void setEnabled(String v) { this.enabled = v == null ? "" : v; }
    public String getAdminUsername() { return adminUsername; }
    public void setAdminUsername(String v) { this.adminUsername = OidcProperties.blank(v) ? "admin" : v.trim(); }
    public String getAdminPassword() { return adminPassword; }
    public void setAdminPassword(String v) { this.adminPassword = v == null ? "" : v; }
    public String getAdminPasswordFile() { return adminPasswordFile; }
    public void setAdminPasswordFile(String v) { this.adminPasswordFile = v == null ? "" : v; }
}
