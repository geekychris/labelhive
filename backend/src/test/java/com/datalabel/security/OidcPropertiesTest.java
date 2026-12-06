package com.datalabel.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OidcPropertiesTest {

    @Test void thereAreNoSiteDefaults() {
        OidcProperties p = new OidcProperties();
        assertThat(p.getIssuer()).isEmpty();
        assertThat(p.getClientId()).isEmpty();
        assertThat(p.getClientSecret()).isEmpty();
        assertThat(p.getBackchannelUrl()).isEmpty();
        assertThat(p.enabled()).isFalse();
        assertThat(p.scopeSet()).containsExactly("openid", "profile", "email");
        assertThat(p.getRoleClaim()).isEqualTo("roles");
        assertThat(p.getRoleMap()).isEmpty();
        assertThatCode(p::validate).doesNotThrowAnyException();   // OIDC off: nothing to check
    }

    @Test void scopesAreSplitOnSpacesAndCommasAndAlwaysIncludeOpenid() {
        OidcProperties p = new OidcProperties();
        p.setScopes("profile,groups  email");
        assertThat(p.scopeSet()).containsExactly("openid", "profile", "groups", "email");
    }

    @Test void secretFileWinsAndIsTrimmed(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("secret");
        Files.writeString(f, "from-file\n");
        OidcProperties p = new OidcProperties();
        p.setClientSecret("plain");
        assertThat(p.resolvedClientSecret()).isEqualTo("plain");
        p.setClientSecretFile(f.toString());
        assertThat(p.resolvedClientSecret()).isEqualTo("from-file");
    }

    @Test void anUnreadableSecretFileNamesTheSetting() {
        OidcProperties p = new OidcProperties();
        p.setClientSecretFile("/nonexistent/secret");
        assertThatThrownBy(p::resolvedClientSecret).hasMessageContaining("OIDC_CLIENT_SECRET_FILE");
    }

    @Test void anIssuerWithoutClientIdOrSecretFailsStartup() {
        OidcProperties p = new OidcProperties();
        p.setIssuer("https://login.example.com");
        assertThatThrownBy(p::validate).hasMessageContaining("OIDC_CLIENT_ID");
        p.setClientId("app");
        assertThatThrownBy(p::validate).hasMessageContaining("OIDC_CLIENT_SECRET");
        p.setClientSecret("s");
        assertThatCode(p::validate).doesNotThrowAnyException();
    }

    @Test void modeFollowsTheIssuerAndTheFlag() {
        assertThat(SignInMode.of("", "")).isEqualTo(new SignInMode(false, true));
        assertThat(SignInMode.of("", "false")).isEqualTo(new SignInMode(false, true));   // standalone cannot turn itself off
        assertThat(SignInMode.of("https://x", "")).isEqualTo(new SignInMode(true, false));
        assertThat(SignInMode.of("https://x", "false")).isEqualTo(new SignInMode(true, false));
        assertThat(SignInMode.of("https://x", "TRUE")).isEqualTo(new SignInMode(true, true));
    }
}
