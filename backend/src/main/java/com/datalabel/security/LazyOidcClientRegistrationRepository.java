package com.datalabel.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * The one client registration ({@link OidcSecurityConfig#REGISTRATION_ID}), built from the
 * provider's discovery document ({@code <issuer>/.well-known/openid-configuration}) on first
 * use. Constructing it does no network I/O, so the app starts while the provider is down.
 * A success is kept; a failure is remembered for {@link #RETRY_AFTER_MS} so a broken provider
 * is not hammered, then tried again.
 *
 * <p>Authorization and end-session endpoints are taken as the provider publishes them (the browser
 * uses them). With a back-channel URL, the token and key endpoints are moved to that origin
 * (path and query kept) so the server reaches the provider by its internal name.
 */
public class LazyOidcClientRegistrationRepository implements ClientRegistrationRepository {

    public static final long RETRY_AFTER_MS = 5_000;
    static final String DISCOVERY_PATH = "/.well-known/openid-configuration";

    private final OidcProperties props;
    private final String clientSecret;
    private final HttpClient http;
    private final ObjectMapper json = new ObjectMapper();
    private final LongSupplier millis;

    private ClientRegistration registration;      // guarded by this
    private long failedAt;                         // guarded by this; 0 = no failure remembered
    private String lastError;                      // guarded by this

    public LazyOidcClientRegistrationRepository(OidcProperties props) { this(props, System::currentTimeMillis); }

    LazyOidcClientRegistrationRepository(OidcProperties props, LongSupplier millis) {
        this.props = props;
        this.clientSecret = props.resolvedClientSecret();
        this.millis = millis;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public ClientRegistration findByRegistrationId(String registrationId) {
        return OidcSecurityConfig.REGISTRATION_ID.equals(registrationId) ? registration() : null;
    }

    /** The registration, discovering it if needed; null when the provider cannot be reached or its document is unusable. */
    public synchronized ClientRegistration registration() {
        if (registration != null) return registration;
        long now = millis.getAsLong();
        if (failedAt != 0 && now - failedAt < RETRY_AFTER_MS) return null;
        try {
            registration = discover();
            failedAt = 0;
            lastError = null;
            return registration;
        } catch (IOException | RuntimeException e) {
            failedAt = now;
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            SignInLog.unavailable("discovery_failed");
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** Why the last discovery failed (null when none is pending); for operators, never shown to users. */
    public synchronized String lastError() { return lastError; }

    private ClientRegistration discover() throws IOException, InterruptedException {
        String issuer = OidcProperties.trimSlash(props.getIssuer());
        String base = props.getBackchannelUrl().isBlank() ? issuer : OidcProperties.trimSlash(props.getBackchannelUrl());
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + DISCOVERY_PATH))
                .timeout(Duration.ofSeconds(5)).header("Accept", "application/json").GET().build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) throw new IOException("discovery returned HTTP " + res.statusCode());
        JsonNode doc = json.readTree(res.body());

        String docIssuer = text(doc, "issuer");
        if (docIssuer == null || !OidcProperties.trimSlash(docIssuer).equals(issuer)) {
            throw new IOException("discovery issuer " + docIssuer + " does not match OIDC_ISSUER");
        }
        JsonNode methods = doc.get("code_challenge_methods_supported");
        if (methods != null && methods.isArray()) {
            boolean s256 = false;
            for (JsonNode m : methods) if ("S256".equals(m.asText())) s256 = true;
            if (!s256) throw new IOException("provider does not support PKCE S256");
        }
        String authorize = required(doc, "authorization_endpoint");
        String token = rebase(required(doc, "token_endpoint"), props.getBackchannelUrl());
        String jwks = rebase(required(doc, "jwks_uri"), props.getBackchannelUrl());

        ClientRegistration.Builder b = ClientRegistration.withRegistrationId(OidcSecurityConfig.REGISTRATION_ID)
                .clientName(hostOf(issuer))
                .clientId(props.getClientId())
                .clientSecret(clientSecret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope(props.scopeSet())
                .issuerUri(issuer)
                .authorizationUri(authorize)
                .tokenUri(token)
                .jwkSetUri(jwks)
                // No userinfo call: the claims (roles included) are read from the ID token.
                .userNameAttributeName("preferred_username");
        String endSession = text(doc, "end_session_endpoint");
        if (endSession != null) b.providerConfigurationMetadata(Map.of("end_session_endpoint", endSession));
        return b.build();
    }

    /** {@code uri} on the origin of {@code backchannel} (path and query kept); unchanged without a back channel. */
    static String rebase(String uri, String backchannel) {
        if (backchannel == null || backchannel.isBlank()) return uri;
        URI back = URI.create(backchannel.trim());
        if (back.getScheme() == null || back.getHost() == null) {
            throw new IllegalStateException("OIDC_BACKCHANNEL_URL is not an absolute URL");
        }
        return UriComponentsBuilder.fromUriString(uri).scheme(back.getScheme()).host(back.getHost())
                .port(back.getPort()).build(true).toUriString();
    }

    static String hostOf(String url) {
        String h = URI.create(url).getHost();
        return h == null ? url : h;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v != null && v.isTextual() && !v.asText().isBlank() ? v.asText() : null;
    }

    private static String required(JsonNode n, String field) throws IOException {
        String v = text(n, field);
        if (v == null) throw new IOException("discovery document has no " + field);
        return v;
    }
}
