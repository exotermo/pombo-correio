package io.messager.core.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.messager.core.application.AccessTokenIssuer;
import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.application.ContactRepository;
import io.messager.core.application.ContactScopeRepository;
import io.messager.core.application.ReceiveInboundMessageUseCase;
import io.messager.core.application.TenantRepository;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.Contact;
import io.messager.core.domain.ContactScope;
import io.messager.core.domain.Tenant;
import io.messager.core.domain.TenantId;
import io.messager.core.infrastructure.security.DashboardAccessTokenIssuer;
import io.messager.core.infrastructure.security.DashboardSessions;
import io.messager.core.infrastructure.security.JwtProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Shared base for HTTP-level integration tests against a real Postgres (Testcontainers). All
 * subclasses share one Spring context (same configuration), so the container starts once per JVM.
 * Uses java.net.http so tests can send any verb/header and read every response header.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("mock-whatsapp")
@Testcontainers
@Import(ApiIT.Database.class)
@TestPropertySource(properties = {
    "messaging.jwt.secret=test-secret-at-least-32-bytes-long-000000",
    "messaging.jwt.issuer=test-issuer",
    "messaging.jwt.audience=test-audience",
    "messaging.admin.token=test-admin-token",
    "messaging.dashboard-auth.mfa-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
    "messaging.channel-credentials.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
    "messaging.rate-limit.ip-per-minute=1000000",
    "messaging.rate-limit.tenant-per-minute=1000000",
    "messaging.rate-limit.integration-per-minute=1000000",
    "messaging.rate-limit.oauth-token-per-minute=1000000",
    "messaging.rate-limit.login-per-minute=1000000",
    "messaging.rate-limit.password-reset-per-minute=1000000",
    "messaging.rate-limit.invite-per-minute=1000000",
    "messaging.rate-limit.admin-per-minute=1000000",
    "messaging.rate-limit.integration-admin-per-minute=1000000",
    "messaging.rate-limit.callbacks-per-minute=1000000",
    "messaging.rate-limit.messages-per-minute=1000000",
    "messaging.rate-limit.heartbeat-per-minute=1000000",
    "messaging.rate-limit.channel-per-minute=1000000",
    "messaging.webhooks.retry-base-seconds=1",
    "messaging.webhooks.retry-factor=1",
    "messaging.webhooks.retry-cap-seconds=1",
    "messaging.webhooks.max-attempts=3",
    "messaging.webhooks.pause-after-failures=5",
    "spring.jpa.properties.hibernate.default_schema=messaging_core"
})
public abstract class ApiIT {
    @TestConfiguration
    static class Database {
        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgresContainer() { return new PostgreSQLContainer<>("postgres:17-alpine"); }
    }

    public static final ObjectMapper JSON = new ObjectMapper();
    public record Resp(int status, java.net.http.HttpHeaders headers, String raw) {
        public JsonNode json() {
            try { return raw == null || raw.isBlank() ? JSON.nullNode() : JSON.readTree(raw); } catch (Exception e) { throw new IllegalStateException(raw, e); }
        }
        public String header(String name) { return headers.firstValue(name).orElse(null); }
    }

    @LocalServerPort protected int port;
    @Autowired protected TenantRepository tenants;
    @Autowired protected AccessTokenIssuer tokens;
    @Autowired protected JwtProperties jwtProperties;
    @Autowired protected DashboardAccessTokenIssuer dashboardTokens;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected DashboardSessions dashboardSessions;
    @Autowired protected ChannelIdentityRepository channelRepository;
    @Autowired protected ContactRepository contactRepository;
    @Autowired protected ContactScopeRepository contactScopes;
    @Autowired protected ReceiveInboundMessageUseCase receiveInbound;
    private final HttpClient client = HttpClient.newHttpClient();

    protected TenantId newTenant() {
        return tenants.save(new Tenant(TenantId.newId(), "Test tenant", "client_" + UUID.randomUUID(), "hash", Instant.now())).id();
    }

    /** Legacy tenant client_credentials token with explicit scopes. */
    protected String techToken(TenantId tenant, String... scopes) {
        return tokens.issue(tenant, "test-client", List.of(scopes)).value();
    }

    /** Human dashboard access token for a synthetic user of the tenant. */
    protected String dashToken(TenantId tenant, String role) {
        return dashboardTokens.issue(UUID.randomUUID(), tenant.value(), role);
    }

    public record DashUser(UUID id, String email, String token, UUID sessionId, TenantId tenant) { }

    /** A real dashboard user (row + live session) with a session-bound access token, as the login flow would issue. */
    protected DashUser dashUser(TenantId tenant, String role) { return dashUser(tenant, role, "ACTIVE"); }

    protected DashUser dashUser(TenantId tenant, String role, String status) {
        UUID id = UUID.randomUUID();
        String email = role.toLowerCase() + "-" + id.toString().substring(0, 8) + "@example.org";
        jdbc.update("INSERT INTO messaging_core.dashboard_users(id,tenant_id,email,role,status) VALUES (?,?,?,?,?)", id, tenant.value(), email, role, status);
        UUID sid = dashboardSessions.create(id, tenant.value(), "127.0.0.1", "test-agent");
        return new DashUser(id, email, dashboardTokens.issue(id, tenant.value(), role, sid), sid, tenant);
    }

    /** Signs an arbitrary claim set with the test secret (expired tokens, malformed claims, ...). */
    protected String rawJwt(Map<String, Object> claims, long ttlSeconds) {
        try {
            Instant now = Instant.now();
            var builder = new JWTClaimsSet.Builder().issuer(jwtProperties.issuer()).audience(jwtProperties.audience())
                .subject("test").issueTime(Date.from(now.minusSeconds(3600))).expirationTime(Date.from(now.plusSeconds(ttlSeconds)))
                .jwtID(UUID.randomUUID().toString());
            claims.forEach(builder::claim);
            var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), builder.build());
            jwt.sign(new MACSigner(jwtProperties.secret().getBytes(StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    protected Resp call(String method, String path, String bearer, String body, String... headers) {
        try {
            var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
            if (body != null) builder.header("Content-Type", "application/json");
            for (int i = 0; i < headers.length; i += 2) builder.header(headers[i], headers[i + 1]);
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return new Resp(response.statusCode(), response.headers(), response.body());
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    protected Resp get(String path, String token) { return call("GET", path, token, null); }
    protected Resp post(String path, String token, String body) { return call("POST", path, token, body); }

    /** OAuth2 client_credentials exchange. */
    protected Resp oauth(String clientId, String secret) {
        try {
            String basic = Base64.getEncoder().encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/oauth/token"))
                .header("Authorization", "Basic " + basic).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials")).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Resp(response.statusCode(), response.headers(), response.body());
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    protected static JsonNode claims(String jwt) {
        try { return JSON.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1])); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Creates an integration through the API as a tenant OWNER and returns the parsed creation response. */
    protected JsonNode createIntegration(TenantId tenant, String slug, String scopesJson) {
        var response = post("/api/v1/integrations", dashToken(tenant, "OWNER"),
            "{\"slug\":\"" + slug + "\",\"name\":\"" + slug + "\",\"integrationType\":\"CUSTOM\",\"requestedScopes\":" + scopesJson + "}");
        if (response.status() != 201) throw new IllegalStateException("integration create failed: " + response.status() + " " + response.raw());
        return response.json();
    }

    protected String integrationToken(JsonNode created) {
        var response = oauth(created.path("clientId").asText(), created.path("clientSecret").asText());
        if (response.status() != 200) throw new IllegalStateException("token failed: " + response.status());
        return response.json().path("access_token").asText();
    }

    protected ChannelIdentity connectedChannel(TenantId tenant) {
        ChannelIdentity created = channelRepository.save(ChannelIdentity.pendingPairing(tenant, ChannelType.WHATSAPP));
        return channelRepository.save(created.connected("+5511" + (long) (Math.random() * 900000000L + 100000000L)));
    }

    /** A contact the tenant has allowed, including the AUTOMATION_INBOUND grant that lets its messages fire callbacks. */
    protected Contact allowedContact(TenantId tenant, String externalId) {
        Contact contact = contactRepository.findOrCreate(tenant, ChannelType.WHATSAPP, externalId);
        contactRepository.updateAllowed(contact.id(), tenant, true);
        contactScopes.replace(contact.id(), tenant, java.util.Set.of(ContactScope.AUTOMATION_INBOUND));
        return contact;
    }

    protected static void await(java.util.function.BooleanSupplier condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) Thread.sleep(150);
    }
}
