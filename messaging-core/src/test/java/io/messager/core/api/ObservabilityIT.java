package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.TenantId;
import io.messager.core.support.ApiIT;
import io.messager.core.support.ReceiverStub;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.TestPropertySource;

@ExtendWith(OutputCaptureExtension.class)
// Spring Boot tests switch metrics/tracing exporters off by default; this test verifies them, so opt back in.
@org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability
@TestPropertySource(properties = {
    "messaging.metrics.token=scrape-token-for-tests",
    "management.tracing.sampling.probability=1.0",
    "management.otlp.tracing.export.enabled=false",
    "messaging.rate-limit.heartbeat-per-minute=2"
})
class ObservabilityIT extends ApiIT {
    private Resp scrape(String token) {
        return token == null ? get("/actuator/prometheus", null) : call("GET", "/actuator/prometheus", null, null, "Authorization", "Bearer " + token);
    }

    @Test
    void prometheusRequiresTheScrapeTokenAndExposesEveryRequiredMetric() throws Exception {
        assertEquals(401, scrape(null).status());
        assertEquals(401, scrape("wrong").status());
        assertEquals(401, get("/actuator/prometheus", dashToken(newTenant(), "OWNER")).status(), "an API token is not a scrape token");

        // generate real traffic for each counter family
        try (var receiver = new ReceiverStub()) {
            TenantId tenant = newTenant();
            String owner = dashToken(tenant, "OWNER");
            var integration = createIntegration(tenant, "obs-" + UUID.randomUUID().toString().substring(0, 8), "[\"messages:send\",\"messages:receive\",\"callbacks:receive\"]");
            String token = integrationToken(integration);
            assertEquals(401, oauth(integration.path("clientId").asText(), "wrong").status());
            for (int i = 0; i < 3; i++) post("/api/v1/integrations/heartbeat", token, null); // 3rd is rate limited
            assertEquals(201, post("/api/v1/callbacks", owner, "{\"url\":\"" + receiver.url() + "\",\"integrationId\":\"" + integration.path("integration").path("id").asText() + "\"}").status());
            ChannelIdentity channel = connectedChannel(tenant);
            allowedContact(tenant, "5511955550001");
            receiveInbound.receive(channel.id(), "obs-1", "5511955550001", "hello");
            assertNotNull(receiver.awaitCount(1, 15_000));
            assertEquals(202, post("/api/v1/messages", techToken(tenant, "messages:send"),
                "{\"channelIdentityId\":\"" + channel.id().value() + "\",\"to\":\"5511955550001\",\"text\":\"reply\"}").status());
            await(() -> scrape("scrape-token-for-tests").raw().contains("messages_sent_total{channel=\"WHATSAPP\",service=\"messaging-core\"} 1"), 15_000);
        }

        var body = scrape("scrape-token-for-tests");
        assertEquals(200, body.status());
        String text = body.raw();
        for (String family : new String[] {"http_requests_total", "http_request_duration_seconds_bucket", "oauth_token_issued_total", "oauth_token_failed_total", "webhook_deliveries_total",
            "webhook_delivery_failures_total", "webhook_retry_total", "messages_received_total", "messages_sent_total", "messages_failed_total", "integration_heartbeat_total",
            "channel_status_changes_total", "rate_limit_rejections_total", "webhook_queue_depth", "rate_limiter_degraded"}) {
            assertTrue(text.contains(family), "missing metric family " + family);
        }
        assertTrue(text.contains("service=\"messaging-core\""));
        assertTrue(text.matches("(?s).*oauth_token_failed_total\\{reason=\"bad_secret\"[^}]*} [1-9].*"), "failed token counted");
        assertTrue(text.matches("(?s).*rate_limit_rejections_total\\{scope=\"endpoint\"[^}]*} [1-9].*"), "endpoint limit counted");
        assertTrue(text.matches("(?s).*webhook_deliveries_total\\{[^}]*status=\"success\"[^}]*} [1-9].*"));
        assertTrue(text.matches("(?s).*messages_received_total\\{channel=\"WHATSAPP\"[^}]*} [1-9].*"));
        // cardinality guard: no tenant/integration/client ids or raw paths with ids as labels
        assertFalse(text.matches("(?s).*http_requests_total\\{[^}]*endpoint=\"[^\"]*[0-9a-f]{8}-[0-9a-f]{4}-.*"), "endpoint label must be a route template");
        assertFalse(text.contains("tenant_id="));
    }

    @Test
    void publicHealthIsStatusOnlyAndTenantHealthIsScoped() {
        var health = get("/actuator/health", null);
        assertEquals(200, health.status());
        assertEquals("UP", health.json().path("status").asText());
        assertFalse(health.json().has("components"), "public health must not leak component details");
        assertEquals(200, get("/actuator/health/liveness", null).status());
        assertEquals(200, get("/actuator/health/readiness", null).status());

        TenantId a = newTenant(), b = newTenant();
        connectedChannel(a);
        var mine = get("/api/v1/system/health", dashToken(a, "VIEWER"));
        assertEquals(200, mine.status());
        JsonNode json = mine.json();
        assertEquals("UP", json.path("status").asText(), json.toString());
        for (String component : new String[] {"db", "workers", "migrations", "callbackQueue", "encryption", "rateLimiter", "adapters"})
            assertEquals("UP", json.path("platform").path(component).asText(), component);
        assertEquals(1, json.path("tenant").path("channels").path("CONNECTED").asInt());
        assertEquals(0, get("/api/v1/system/health", dashToken(b, "VIEWER")).json().path("tenant").path("channels").size(), "other tenants see none of it");
        assertFalse(mine.raw().contains("jdbc:"), "no infrastructure details");
        assertEquals(403, get("/api/v1/system/health", dashToken(a, "BILLING")).status());
        assertEquals(403, get("/api/v1/system/health", techToken(a, "channels:manage")).status());
        assertEquals(401, get("/api/v1/system/health", null).status());
    }

    @Test
    void logsAreStructuredCorrelatedAndFreeOfSecrets(CapturedOutput output) throws Exception {
        TenantId tenant = newTenant();
        var integration = createIntegration(tenant, "log-" + UUID.randomUUID().toString().substring(0, 8), "[\"messages:send\"]");
        String secret = integration.path("clientSecret").asText(), token = integrationToken(integration);
        assertEquals(401, oauth(integration.path("clientId").asText(), "definitely-wrong-secret-value").status());
        String requestId = UUID.randomUUID().toString();
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        var response = call("GET", "/api/v1/integrations/me", token, null, "X-Request-Id", requestId, "traceparent", "00-" + traceId + "-00f067aa0ba902b7-01");
        assertEquals(200, response.status());
        assertEquals(403, get("/api/v1/audit-events", token).status());
        Thread.sleep(300);

        String all = output.getAll();
        assertFalse(all.contains(secret), "client secret must never be logged");
        assertFalse(all.contains(token), "access token must never be logged");
        assertFalse(all.contains("definitely-wrong-secret-value"));
        List<JsonNode> accessLines = new ArrayList<>();
        for (String line : all.split("\n")) {
            if (line.startsWith("{") && line.contains("\"http.access\"") || line.startsWith("{") && line.contains("http.access")) {
                try { accessLines.add(JSON.readTree(line)); } catch (Exception ignored) { /* not a JSON line */ }
            }
        }
        JsonNode mine = accessLines.stream().filter(l -> requestId.equals(l.path("request_id").asText())).findFirst().orElseThrow(() -> new AssertionError("no access log for request id; got " + accessLines.size() + " lines"));
        assertEquals("messaging-core", mine.path("service").asText());
        assertEquals("INFO", mine.path("level").asText());
        assertFalse(mine.path("timestamp").asText().isBlank());
        assertEquals("GET /api/v1/integrations/me", mine.path("endpoint").asText());
        assertEquals("200", mine.path("status").asText());
        assertTrue(Long.parseLong(mine.path("duration_ms").asText()) >= 0);
        assertEquals(tenant.value().toString(), mine.path("tenant_id").asText());
        assertEquals(integration.path("integration").path("id").asText(), mine.path("integration_id").asText());
        assertEquals(traceId, mine.path("trace_id").asText(), "W3C traceparent is propagated into logs");
        JsonNode denied = accessLines.stream().filter(l -> "403".equals(l.path("status").asText())).findFirst().orElseThrow();
        assertEquals("forbidden", denied.path("error_code").asText());
        assertFalse(mine.toString().contains("Bearer"), "no headers in logs");
    }
}
