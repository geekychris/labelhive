package com.datalabel.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.registration.ClientRegistration;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class LazyOidcClientRegistrationRepositoryTest {

    private static OidcProperties props(String issuer, String backchannel) {
        OidcProperties p = new OidcProperties();
        p.setIssuer(issuer);
        p.setBackchannelUrl(backchannel);
        p.setClientId("app");
        p.setClientSecret("s3cret");
        return p;
    }

    @Test void constructingDoesNoNetworkAndTheAppStartsWithTheProviderDown() {
        // Nothing listens on port 9: constructing must not touch it.
        var repo = new LazyOidcClientRegistrationRepository(props("http://127.0.0.1:9", ""));
        assertThat(repo).isNotNull();
        assertThat(repo.findByRegistrationId("oidc")).isNull();
        assertThat(repo.lastError()).isNotBlank();
    }

    @Test void firstLookupDiscoversAndCaches() {
        try (var provider = new FakeProvider()) {
            var repo = new LazyOidcClientRegistrationRepository(props(provider.issuer() + "/", ""));
            ClientRegistration r = repo.findByRegistrationId("oidc");
            assertThat(r).isNotNull();
            assertThat(r.getRegistrationId()).isEqualTo("oidc");
            assertThat(r.getClientId()).isEqualTo("app");
            assertThat(r.getClientName()).isEqualTo("127.0.0.1");
            assertThat(r.getProviderDetails().getAuthorizationUri()).isEqualTo(provider.issuer() + "/authorize");
            assertThat(r.getProviderDetails().getTokenUri()).isEqualTo(provider.issuer() + "/token?x=1");
            assertThat(r.getProviderDetails().getJwkSetUri()).isEqualTo(provider.issuer() + "/jwks");
            assertThat(r.getProviderDetails().getConfigurationMetadata()).containsEntry("end_session_endpoint", provider.issuer() + "/logout");
            assertThat(r.getScopes()).containsExactly("openid", "profile", "email");
            assertThat(repo.findByRegistrationId("oidc")).isSameAs(r);
            assertThat(provider.hits.get()).isEqualTo(1);
            assertThat(repo.findByRegistrationId("other")).isNull();
        }
    }

    @Test void aFailureIsCachedForFiveSecondsThenRetried() {
        try (var provider = new FakeProvider()) {
            provider.status = 503;
            AtomicLong now = new AtomicLong(1_000_000);
            var repo = new LazyOidcClientRegistrationRepository(props(provider.issuer(), ""), now::get);
            assertThat(repo.registration()).isNull();
            assertThat(repo.registration()).isNull();
            assertThat(provider.hits.get()).isEqualTo(1);       // not hammered

            provider.status = 200;
            now.addAndGet(4_000);
            assertThat(repo.registration()).isNull();            // still inside the window
            now.addAndGet(1_500);
            assertThat(repo.registration()).isNotNull();         // retried and recovered
            assertThat(repo.lastError()).isNull();
            assertThat(provider.hits.get()).isEqualTo(2);
        }
    }

    @Test void anIssuerMismatchIsRejected() {
        try (var provider = new FakeProvider()) {
            provider.issuerOverride = "https://elsewhere.example";
            var repo = new LazyOidcClientRegistrationRepository(props(provider.issuer(), ""));
            assertThat(repo.registration()).isNull();
            assertThat(repo.lastError()).contains("does not match OIDC_ISSUER");
        }
    }

    @Test void theBackchannelMovesTokenAndKeysButNotAuthorize() {
        try (var provider = new FakeProvider()) {
            // Fetched from the back channel; the document names the public host everywhere.
            provider.issuerOverride = "https://auth.example.org";
            provider.advertised = "https://auth.example.org";
            var repo = new LazyOidcClientRegistrationRepository(props("https://auth.example.org", provider.issuer()));
            ClientRegistration r = repo.registration();
            assertThat(r).isNotNull();
            assertThat(r.getProviderDetails().getAuthorizationUri()).isEqualTo("https://auth.example.org/authorize");
            assertThat(r.getProviderDetails().getTokenUri()).isEqualTo(provider.issuer() + "/token?x=1");
            assertThat(r.getProviderDetails().getJwkSetUri()).isEqualTo(provider.issuer() + "/jwks");
            assertThat(r.getProviderDetails().getIssuerUri()).isEqualTo("https://auth.example.org");
        }
        assertThat(LazyOidcClientRegistrationRepository.rebase("https://auth.example.org/oidc/token?a=b",
                "https://auth.lan:8443")).isEqualTo("https://auth.lan:8443/oidc/token?a=b");
        assertThat(LazyOidcClientRegistrationRepository.rebase("https://auth.example.org/keys", "")).isEqualTo("https://auth.example.org/keys");
    }

    @Test void scopesComeFromTheSettings() {
        try (var provider = new FakeProvider()) {
            var p = props(provider.issuer(), "");
            p.setScopes("profile, groups");
            ClientRegistration r = new LazyOidcClientRegistrationRepository(p).registration();
            assertThat(r.getScopes()).containsExactly("openid", "profile", "groups");
        }
    }

    @Test void aProviderWithoutS256IsRejectedButAnAbsentFieldIsAccepted() {
        try (var provider = new FakeProvider()) {
            provider.extra = ",\"code_challenge_methods_supported\":[\"plain\"]";
            var repo = new LazyOidcClientRegistrationRepository(props(provider.issuer(), ""));
            assertThat(repo.registration()).isNull();
            assertThat(repo.lastError()).contains("S256");
            provider.extra = ",\"code_challenge_methods_supported\":[\"plain\",\"S256\"]";
            assertThat(new LazyOidcClientRegistrationRepository(props(provider.issuer(), "")).registration()).isNotNull();
        }
    }
}
