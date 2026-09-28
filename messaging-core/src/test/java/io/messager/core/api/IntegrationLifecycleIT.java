package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.domain.TenantId;
import io.messager.core.support.ApiIT;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IntegrationLifecycleIT extends ApiIT {
    private static String slug(String prefix) { return prefix + "-" + UUID.randomUUID().toString().substring(0, 8); }

    @Test
    void secretIsShownOnceStoredHashedAndNeverLeaked() {
        TenantId tenant = newTenant();
        JsonNode created = createIntegration(tenant, slug("crm"), "[\"messages:send\"]");
        String secret = created.path("clientSecret").asText();
        String id = created.path("integration").path("id").asText();
        assertFalse(secret.isBlank());
        String owner = dashToken(tenant, "OWNER");
        for (String path : new String[] {"/api/v1/integrations/" + id, "/api/v1/integrations"}) {
            assertFalse(get(path, owner).raw().contains(secret), path);
        }
        String stored = jdbc.queryForObject("SELECT client_secret_hash FROM messaging_core.integration_credentials WHERE integration_id=?::uuid", String.class, id);
        assertNotEquals(secret, stored);
        assertTrue(stored.startsWith("$2"), "BCrypt hash expected");
        Integer leaks = jdbc.queryForObject("SELECT (SELECT count(*) FROM messaging_core.audit_events WHERE details LIKE ? OR coalesce(error,'') LIKE ?)"
            + " + (SELECT count(*) FROM messaging_core.integration_events WHERE details LIKE ?)", Integer.class, "%" + secret + "%", "%" + secret + "%", "%" + secret + "%");
        assertEquals(0, leaks);
    }

    @Test
    void tokenCarriesIntegrationClaimsAndMeWorks() {
        TenantId tenant = newTenant();
        JsonNode created = createIntegration(tenant, slug("agent"), "[\"messages:send\",\"messages:read\"]");
        String token = integrationToken(created);
        JsonNode claims = claims(token);
        assertEquals("integration", claims.path("token_use").asText());
        assertEquals(created.path("integration").path("id").asText(), claims.path("integration_id").asText());
        assertEquals(tenant.value().toString(), claims.path("tenant_id").asText());
        Set<String> scopes = new HashSet<>();
        claims.path("scope").forEach(n -> scopes.add(n.asText()));
        assertEquals(Set.of("messages:send", "messages:read"), scopes);
        var me = get("/api/v1/integrations/me", token);
        assertEquals(200, me.status());
        assertEquals(created.path("clientId").asText(), me.json().path("clientId").asText());
        assertEquals(200, post("/api/v1/integrations/heartbeat", token, null).status());
        assertNotNull(get("/api/v1/integrations/me", token).json().path("lastSeenAt").asText(null));
        // a human/technical token is not an integration
        assertEquals(403, get("/api/v1/integrations/me", dashToken(tenant, "OWNER")).status());
        assertEquals(403, post("/api/v1/integrations/heartbeat", techToken(tenant, "messages:send"), null).status());
    }

    @Test
    void disabledIntegrationCannotIssueTokensAndEnableRestoresIt() {
        TenantId tenant = newTenant();
        JsonNode created = createIntegration(tenant, slug("crm"), "[\"messages:send\"]");
        String id = created.path("integration").path("id").asText(), owner = dashToken(tenant, "OWNER");
        assertEquals(200, oauth(created.path("clientId").asText(), created.path("clientSecret").asText()).status());
        assertEquals("DISABLED", post("/api/v1/integrations/" + id + "/disable", owner, null).json().path("status").asText());
        var denied = oauth(created.path("clientId").asText(), created.path("clientSecret").asText());
        assertEquals(401, denied.status());
        assertEquals(200, post("/api/v1/integrations/" + id + "/enable", owner, null).status());
        assertEquals(200, oauth(created.path("clientId").asText(), created.path("clientSecret").asText()).status());
        assertTrue(actions(tenant).containsAll(Set.of("INTEGRATION_CREATED", "INTEGRATION_DISABLED", "INTEGRATION_ENABLED", "INTEGRATION_TOKEN_ISSUED", "INTEGRATION_TOKEN_DENIED")));
    }

    @Test
    void rotationInvalidatesTheOldSecret() {
        TenantId tenant = newTenant();
        JsonNode created = createIntegration(tenant, slug("crm"), "[\"messages:send\"]");
        String id = created.path("integration").path("id").asText(), clientId = created.path("clientId").asText();
        String oldSecret = created.path("clientSecret").asText();
        var rotated = post("/api/v1/integrations/" + id + "/rotate-secret", dashToken(tenant, "ADMIN"), null);
        assertEquals(200, rotated.status());
        String newSecret = rotated.json().path("clientSecret").asText();
        assertNotEquals(oldSecret, newSecret);
        assertEquals(401, oauth(clientId, oldSecret).status());
        assertEquals(200, oauth(clientId, newSecret).status());
        assertFalse(get("/api/v1/integrations/" + id, dashToken(tenant, "ADMIN")).raw().contains(newSecret));
        assertTrue(actions(tenant).contains("INTEGRATION_SECRET_ROTATED"));
    }

    @Test
    void scopesAreValidatedAndChangesAreAudited() {
        TenantId tenant = newTenant();
        String owner = dashToken(tenant, "OWNER");
        var unsupported = post("/api/v1/integrations", owner, "{\"slug\":\"" + slug("x") + "\",\"name\":\"x\",\"integrationType\":\"CUSTOM\",\"requestedScopes\":[\"dashboard:admin\"]}");
        assertEquals(422, unsupported.status());
        assertEquals("invalid_scope", unsupported.json().path("code").asText());
        var agent = post("/api/v1/integrations", owner, "{\"slug\":\"" + slug("ai") + "\",\"name\":\"x\",\"integrationType\":\"AI_AGENT\",\"requestedScopes\":[\"channels:manage\"]}");
        assertEquals(422, agent.status());
        assertEquals(422, post("/api/v1/integrations", owner, "{\"slug\":\"Bad Slug!\",\"name\":\"x\",\"integrationType\":\"CUSTOM\"}").status());

        JsonNode created = createIntegration(tenant, slug("crm"), "[\"messages:send\"]");
        String id = created.path("integration").path("id").asText();
        var patched = call("PATCH", "/api/v1/integrations/" + id, owner, "{\"name\":\"Renamed\",\"requestedScopes\":[\"messages:send\",\"contacts:read\"]}");
        assertEquals(200, patched.status());
        assertEquals("Renamed", patched.json().path("name").asText());
        assertEquals(422, call("PATCH", "/api/v1/integrations/" + id, owner, "{\"requestedScopes\":[\"root\"]}").status());
        Set<String> actions = actions(tenant);
        assertTrue(actions.contains("INTEGRATION_UPDATED"));
        assertTrue(actions.contains("INTEGRATION_SCOPE_CHANGED"));
    }

    @Test
    void slugIsUniquePerTenantAndAiAgentPresetHasNoManagementScopes() {
        TenantId a = newTenant(), b = newTenant();
        String ownerA = dashToken(a, "OWNER");
        var first = post("/api/v1/integrations", ownerA, "{\"slug\":\"agente\",\"name\":\"Agente\",\"integrationType\":\"AI_AGENT\",\"preset\":\"AI_AGENT\"}");
        assertEquals(201, first.status());
        Set<String> scopes = new HashSet<>();
        first.json().path("integration").path("scopes").forEach(n -> scopes.add(n.asText()));
        assertEquals(Set.of("messages:read", "messages:send", "messages:receive", "callbacks:receive", "tasks:read", "tasks:create", "tasks:execute"), scopes);
        var dup = post("/api/v1/integrations", ownerA, "{\"slug\":\"agente\",\"name\":\"Other\",\"integrationType\":\"CUSTOM\"}");
        assertEquals(409, dup.status());
        assertEquals("integration_slug_conflict", dup.json().path("code").asText());
        assertEquals(201, post("/api/v1/integrations", dashToken(b, "OWNER"), "{\"slug\":\"agente\",\"name\":\"Agente\",\"integrationType\":\"AI_AGENT\",\"preset\":\"AI_AGENT\"}").status());
        String tokenClientId = first.json().path("clientId").asText();
        assertTrue(tokenClientId.startsWith("agente-"));
    }

    @Test
    void revocationIsPermanent() {
        TenantId tenant = newTenant();
        JsonNode created = createIntegration(tenant, slug("crm"), "[\"messages:send\"]");
        String id = created.path("integration").path("id").asText(), owner = dashToken(tenant, "OWNER");
        assertEquals("REVOKED", post("/api/v1/integrations/" + id + "/revoke", owner, null).json().path("status").asText());
        assertEquals(401, oauth(created.path("clientId").asText(), created.path("clientSecret").asText()).status());
        assertEquals(409, post("/api/v1/integrations/" + id + "/enable", owner, null).status());
        assertEquals(409, post("/api/v1/integrations/" + id + "/rotate-secret", owner, null).status());
    }

    @Test
    void listIsPaginatedFilteredAndSorted() {
        TenantId tenant = newTenant();
        for (int i = 0; i < 3; i++) createIntegration(tenant, slug("bulk" + i), "[]");
        String owner = dashToken(tenant, "OWNER");
        var page = get("/api/v1/integrations?size=2&page=0&sort=name,asc", owner);
        assertEquals(200, page.status());
        assertEquals(2, page.json().size());
        assertEquals("3", page.header("X-Total-Count"));
        assertEquals(1, get("/api/v1/integrations?size=2&page=1", owner).json().size());
        assertEquals(400, get("/api/v1/integrations?sort=password,asc", owner).status());
        assertEquals(400, get("/api/v1/integrations?size=0", owner).status());
        assertEquals(0, get("/api/v1/integrations?status=DISABLED", owner).json().size());
        assertEquals(3, get("/api/v1/integrations?size=1000", owner).json().size());
    }

    private Set<String> actions(TenantId tenant) {
        return new HashSet<>(jdbc.queryForList("SELECT DISTINCT action FROM messaging_core.audit_events WHERE tenant_id=?", String.class, tenant.value()));
    }
}
