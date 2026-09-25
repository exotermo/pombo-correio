package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.application.ContactRepository;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.TenantId;
import io.messager.core.support.ApiIT;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Tenant A must never see, change or infer anything about tenant B — across every resource family. */
class TenantIsolationIT extends ApiIT {
    @Autowired ContactRepository contacts;

    @Test
    void channelsAreInvisibleAndImmutableAcrossTenants() {
        TenantId a = newTenant(), b = newTenant();
        String tokenA = techToken(a, "channels:manage"), tokenB = techToken(b, "channels:manage");
        var created = post("/api/v1/channels", tokenA, "{\"channelType\":\"WHATSAPP\"}");
        assertEquals(200, created.status());
        String channelId = created.json().path("id").asText();

        assertEquals(404, get("/api/v1/channels/" + channelId, tokenB).status());
        var cancel = post("/api/v1/channels/" + channelId + "/cancel", tokenB, null);
        assertEquals(404, cancel.status());
        assertEquals("not_found", cancel.json().path("code").asText());
        assertEquals(0, get("/api/v1/channels", tokenB).json().size());
        assertNotEquals("CANCELED", get("/api/v1/channels/" + channelId, tokenA).json().path("status").asText());
    }

    @Test
    void auditTrailIsTenantScoped() {
        TenantId a = newTenant(), b = newTenant();
        String tokenA = techToken(a, "channels:manage"), tokenB = techToken(b, "channels:manage");
        assertEquals(200, post("/api/v1/channels", tokenA, "{\"channelType\":\"WHATSAPP\"}").status());
        var forA = get("/api/v1/audit-events", tokenA).json();
        assertTrue(forA.size() >= 1);
        assertEquals(0, get("/api/v1/audit-events", tokenB).json().size());
        for (JsonNode event : forA) assertFalse(event.path("details").asText().isBlank());
    }

    @Test
    void contactsGroupsAndMessagesAreTenantScoped() {
        TenantId a = newTenant(), b = newTenant();
        var contact = contacts.findOrCreate(a, ChannelType.WHATSAPP, "+5511988887777");
        String tokenB = techToken(b, "channels:manage", "messages:send");
        String id = contact.id().value().toString();
        assertEquals(404, post("/api/v1/contacts/" + id + "/allow", tokenB, null).status());
        assertEquals(404, get("/api/v1/contacts/" + id + "/scopes", tokenB).status());
        assertEquals(0, get("/api/v1/contacts", tokenB).json().size());
        assertEquals(404, get("/api/v1/messages/" + UUID.randomUUID(), tokenB).status());
        // sending through someone else's channel id looks exactly like an unknown channel
        var send = post("/api/v1/messages", tokenB, "{\"channelIdentityId\":\"" + UUID.randomUUID() + "\",\"to\":\"x\",\"text\":\"hi\"}");
        assertEquals(404, send.status());
    }

    @Test
    void integrationsAreTenantScoped() {
        TenantId a = newTenant(), b = newTenant();
        JsonNode created = createIntegration(a, "crm-" + UUID.randomUUID().toString().substring(0, 8), "[\"messages:send\"]");
        String id = created.path("integration").path("id").asText();
        String ownerB = dashToken(b, "OWNER");
        assertEquals(404, get("/api/v1/integrations/" + id, ownerB).status());
        assertEquals(404, post("/api/v1/integrations/" + id + "/rotate-secret", ownerB, null).status());
        assertEquals(404, post("/api/v1/integrations/" + id + "/disable", ownerB, null).status());
        assertEquals(404, call("PATCH", "/api/v1/integrations/" + id, ownerB, "{\"name\":\"x\"}").status());
        assertEquals(0, get("/api/v1/integrations", ownerB).json().size());
        assertEquals("ACTIVE", get("/api/v1/integrations/" + id, dashToken(a, "OWNER")).json().path("status").asText());
    }

    @Test
    void integrationTokenCannotReachAdministrativeEndpoints() {
        TenantId a = newTenant();
        JsonNode created = createIntegration(a, "bot-" + UUID.randomUUID().toString().substring(0, 8), "[\"messages:send\",\"messages:read\"]");
        String token = integrationToken(created);
        String ownId = created.path("integration").path("id").asText();
        assertEquals(403, get("/api/v1/integrations", token).status());
        assertEquals(403, post("/api/v1/integrations", token, "{\"slug\":\"evil\",\"name\":\"e\",\"integrationType\":\"CUSTOM\",\"requestedScopes\":[\"audit:read\"]}").status());
        assertEquals(403, call("PATCH", "/api/v1/integrations/" + ownId, token, "{\"requestedScopes\":[\"channels:manage\"]}").status());
        assertEquals(403, post("/api/v1/integrations/" + ownId + "/rotate-secret", token, null).status());
        assertEquals(403, get("/api/v1/audit-events", token).status());
        assertEquals(403, post("/api/v1/channels", token, "{\"channelType\":\"WHATSAPP\"}").status());
        assertEquals(200, get("/api/v1/integrations/me", token).status());
        // scopes cannot be self-escalated: still no audit access afterwards
        assertEquals(403, get("/api/v1/audit-events", token).status());
    }

    @Test
    void viewerCannotMutateAndOperatorCannotAdminister() {
        TenantId a = newTenant();
        assertEquals(403, post("/api/v1/channels", dashToken(a, "VIEWER"), "{\"channelType\":\"WHATSAPP\"}").status());
        assertEquals(403, post("/api/v1/integrations", dashToken(a, "OPERATOR"), "{\"slug\":\"x1\",\"name\":\"x\",\"integrationType\":\"CUSTOM\"}").status());
        assertEquals(200, get("/api/v1/channels", dashToken(a, "VIEWER")).status());
        assertEquals(200, get("/api/v1/audit-events", dashToken(a, "VIEWER")).status());
        assertEquals(403, get("/api/v1/audit-events", dashToken(a, "BILLING")).status());
    }

    @Test
    void authenticationFailuresUseTheErrorContract() {
        TenantId a = newTenant();
        var noToken = get("/api/v1/channels", null);
        assertEquals(401, noToken.status());
        assertEquals("unauthorized", noToken.json().path("code").asText());
        assertNotNull(noToken.header("X-Request-Id"));

        String expired = rawJwt(Map.of("tenant_id", a.value().toString(), "token_use", "technical", "scope", java.util.List.of("channels:manage")), -60);
        var expiredResponse = get("/api/v1/channels", expired);
        assertEquals(401, expiredResponse.status());
        assertEquals("unauthorized", expiredResponse.json().path("code").asText());

        var missingScope = post("/api/v1/channels", techToken(a, "messages:send"), "{\"channelType\":\"WHATSAPP\"}");
        assertEquals(403, missingScope.status());
        assertEquals("forbidden", missingScope.json().path("code").asText());
        assertEquals("operation is not allowed", missingScope.json().path("message").asText());

        for (String badTenant : new String[] {"not-a-uuid", ""}) {
            String bad = rawJwt(Map.of("tenant_id", badTenant, "token_use", "technical", "scope", java.util.List.of("channels:manage")), 300);
            var response = get("/api/v1/channels", bad);
            assertEquals(403, response.status(), "tenant_id=" + badTenant);
            assertEquals("forbidden", response.json().path("code").asText());
        }
        String noTenant = rawJwt(Map.of("token_use", "technical", "scope", java.util.List.of("channels:manage")), 300);
        assertEquals(403, get("/api/v1/channels", noTenant).status());

        var missing = get("/api/v1/channels/" + UUID.randomUUID(), techToken(a, "channels:manage"));
        assertEquals(404, missing.status());
        assertEquals("not_found", missing.json().path("code").asText());
    }

    @Test
    void deniedRequestsAreAuditedForTheTenant() {
        TenantId a = newTenant();
        assertEquals(403, post("/api/v1/channels", techToken(a, "messages:send"), "{\"channelType\":\"WHATSAPP\"}").status());
        Integer denied = jdbc.queryForObject("SELECT count(*) FROM messaging_core.audit_events WHERE tenant_id=? AND action='ACCESS_DENIED' AND result='DENIED'", Integer.class, a.value());
        assertEquals(1, denied);
    }
}
