package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.application.WebhookSignature;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.TenantId;
import io.messager.core.support.ApiIT;
import io.messager.core.support.ReceiverStub;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** End-to-end webhook behaviour through the real Postgres-polled worker: signing, retries, dead letter, pause, isolation. */
class WebhookDeliveryIT extends ApiIT {
    private JsonNode register(TenantId tenant, String url, int contractVersion) {
        var response = post("/api/v1/callbacks", dashToken(tenant, "OWNER"), "{\"url\":\"" + url + "\",\"contractVersion\":" + contractVersion + "}");
        assertEquals(201, response.status(), response.raw());
        return response.json();
    }

    private void inbound(ChannelIdentity channel, String from, String text) {
        receiveInbound.receive(channel.id(), "wamid-" + UUID.randomUUID(), from, text);
    }

    @Test
    void contractV2DeliveryIsSignedTimestampedAndVerifiable() throws Exception {
        try (var receiver = new ReceiverStub()) {
            TenantId tenant = newTenant();
            JsonNode callback = register(tenant, receiver.url(), 2);
            String secret = callback.path("secret").asText();
            ChannelIdentity channel = connectedChannel(tenant);
            allowedContact(tenant, "5511999990001");

            inbound(channel, "5511999990001", "Preciso de ajuda");
            var hit = receiver.awaitCount(1, 15_000);
            assertNotNull(hit, "worker should deliver within the poll window");

            assertEquals("1", hit.headers().get("x-webhook-attempt"));
            assertNotNull(hit.headers().get("x-webhook-id"));
            assertDoesNotThrow(() -> UUID.fromString(hit.headers().get("x-request-id")));
            var verdict = WebhookSignature.verifyV2(secret, hit.headers().get("x-webhook-timestamp"), hit.headers().get("x-signature"), hit.body(),
                hit.headers().get("x-webhook-id"), Duration.ofMinutes(5), Instant.now(), new WebhookSignature.InMemoryReplayGuard(Duration.ofMinutes(10)));
            assertTrue(verdict.valid(), verdict.reason());

            JsonNode event = JSON.readTree(hit.body());
            assertEquals("MESSAGE_RECEIVED", event.path("eventType").asText());
            assertEquals(tenant.value().toString(), event.path("tenantId").asText());
            assertEquals(channel.id().value().toString(), event.path("channel").path("id").asText());
            assertEquals("WHATSAPP", event.path("channel").path("type").asText());
            assertEquals("5511999990001", event.path("contact").path("externalId").asText());
            assertEquals("Preciso de ajuda", event.path("message").path("text").asText());
            assertFalse(event.path("eventId").asText().isBlank());

            // a captured request cannot be replayed, nor accepted once its timestamp is stale
            var guard = new WebhookSignature.InMemoryReplayGuard(Duration.ofMinutes(10));
            assertTrue(WebhookSignature.verifyV2(secret, hit.headers().get("x-webhook-timestamp"), hit.headers().get("x-signature"), hit.body(), "same", Duration.ofMinutes(5), Instant.now(), guard).valid());
            assertEquals("replay", WebhookSignature.verifyV2(secret, hit.headers().get("x-webhook-timestamp"), hit.headers().get("x-signature"), hit.body(), "same", Duration.ofMinutes(5), Instant.now(), guard).reason());
            assertEquals("timestamp_out_of_tolerance", WebhookSignature.verifyV2(secret, hit.headers().get("x-webhook-timestamp"), hit.headers().get("x-signature"), hit.body(), "other",
                Duration.ofMinutes(5), Instant.now().plusSeconds(3600), null).reason());

            String owner = dashToken(tenant, "OWNER");
            String id = callback.path("id").asText();
            await(() -> "DONE".equals(get("/api/v1/callbacks/" + id + "/deliveries", owner).json().path(0).path("status").asText()), 5000);
            var deliveries = get("/api/v1/callbacks/" + id + "/deliveries", owner);
            assertEquals("DONE", deliveries.json().path(0).path("status").asText());
            assertFalse(deliveries.raw().contains("Preciso de ajuda"), "history must not expose message text");
            var attempts = get("/api/v1/callbacks/deliveries/" + deliveries.json().path(0).path("id").asText() + "/attempts", owner).json();
            assertEquals(1, attempts.size());
            assertEquals("SUCCESS", attempts.get(0).path("outcome").asText());
            assertEquals(200, attempts.get(0).path("httpStatus").asInt());
            Integer events = jdbc.queryForObject("SELECT count(*) FROM messaging_core.domain_events WHERE tenant_id=? AND event_type='MESSAGE_RECEIVED'", Integer.class, tenant.value());
            assertEquals(1, events);
        }
    }

    @Test
    void legacySubscriptionKeepsBodyOnlySignatureAndOriginalPayload() throws Exception {
        try (var receiver = new ReceiverStub()) {
            TenantId tenant = newTenant();
            var created = post("/api/v1/callbacks", techToken(tenant, "callbacks:manage"), "{\"url\":\"" + receiver.url() + "\"}");
            assertEquals(201, created.status());
            assertEquals(1, created.json().path("contractVersion").asInt());
            ChannelIdentity channel = connectedChannel(tenant);
            allowedContact(tenant, "5511999990002");
            inbound(channel, "5511999990002", "oi");
            var hit = receiver.awaitCount(1, 15_000);
            assertNotNull(hit);
            assertEquals(WebhookSignature.sign(created.json().path("secret").asText(), 0, hit.body(), 1), hit.headers().get("x-signature"));
            JsonNode body = JSON.readTree(hit.body());
            assertEquals("inbound_message", body.path("eventType").asText());
            assertEquals("5511999990002", body.path("from").asText());
            assertFalse(body.has("eventId"));
        }
    }

    @Test
    void failuresRetryThenDeadLetterThenAutoPauseAndManualRetryRecovers() throws Exception {
        try (var receiver = new ReceiverStub()) {
            receiver.status.set(500);
            TenantId tenant = newTenant();
            JsonNode callback = register(tenant, receiver.url(), 2);
            String id = callback.path("id").asText(), owner = dashToken(tenant, "OWNER");
            ChannelIdentity channel = connectedChannel(tenant);
            allowedContact(tenant, "5511999990003");
            inbound(channel, "5511999990003", "one");
            inbound(channel, "5511999990003", "two");

            // 2 deliveries x 3 attempts = 6 consecutive failures >= threshold 5 -> dead letters + auto pause
            await(() -> "PAUSED".equals(get("/api/v1/callbacks/" + id, owner).json().path("status").asText()), 40_000);
            JsonNode view = get("/api/v1/callbacks/" + id, owner).json();
            assertEquals("PAUSED", view.path("status").asText());
            assertEquals("AUTO_CONSECUTIVE_FAILURES", view.path("pausedReason").asText());

            await(() -> get("/api/v1/callbacks/" + id + "/deliveries?status=DEAD", owner).json().size() >= 1, 10_000);
            var dead = get("/api/v1/callbacks/" + id + "/deliveries?status=DEAD", owner).json();
            assertTrue(dead.size() >= 1);
            String deadId = dead.get(0).path("id").asText();
            var attempts = get("/api/v1/callbacks/deliveries/" + deadId + "/attempts", owner).json();
            assertTrue(attempts.size() >= 3 || dead.get(0).path("attempt").asInt() >= 3);
            assertEquals("HTTP_ERROR", attempts.get(0).path("outcome").asText());
            assertEquals(500, attempts.get(0).path("httpStatus").asInt());
            assertEquals("1", receiver.received.get(0).headers().get("x-webhook-attempt"));
            assertTrue(receiver.received.stream().anyMatch(r -> "2".equals(r.headers().get("x-webhook-attempt"))), "retries carry an incremented attempt");
            Integer sameWebhookId = jdbc.queryForObject("SELECT count(DISTINCT id) FROM messaging_core.callback_deliveries WHERE callback_subscription_id=?::uuid", Integer.class, id);
            assertEquals(2, sameWebhookId);
            assertTrue(actions(tenant).contains("CALLBACK_AUTO_PAUSED"));

            // paused: test is refused; recovery = fix receiver, resume, retry dead letters
            assertEquals(409, post("/api/v1/callbacks/" + id + "/test", owner, null).status());
            receiver.status.set(200);
            assertEquals("ACTIVE", post("/api/v1/callbacks/" + id + "/resume", owner, null).json().path("status").asText());
            var retry = post("/api/v1/callbacks/" + id + "/retry", owner, null);
            assertEquals(202, retry.status());
            assertTrue(retry.json().path("requeued").asInt() >= 1);
            await(() -> get("/api/v1/callbacks/" + id + "/deliveries?status=DEAD", owner).json().size() == 0, 20_000);
            assertEquals(0, get("/api/v1/callbacks/" + id + "/deliveries?status=DEAD", owner).json().size());
            assertTrue(actions(tenant).containsAll(java.util.Set.of("CALLBACK_RESUMED", "CALLBACK_RETRY_REQUESTED")));
        }
    }

    @Test
    void testEndpointQueuesAnEventAndPauseHoldsDeliveries() throws Exception {
        try (var receiver = new ReceiverStub()) {
            TenantId tenant = newTenant();
            JsonNode callback = register(tenant, receiver.url(), 2);
            String id = callback.path("id").asText(), owner = dashToken(tenant, "OWNER");
            var test = post("/api/v1/callbacks/" + id + "/test", owner, null);
            assertEquals(202, test.status());
            assertNotNull(receiver.awaitCount(1, 15_000));
            assertEquals("WEBHOOK_TEST", JSON.readTree(receiver.received.get(0).body()).path("eventType").asText());

            assertEquals("PAUSED", post("/api/v1/callbacks/" + id + "/pause", owner, null).json().path("status").asText());
            ChannelIdentity channel = connectedChannel(tenant);
            allowedContact(tenant, "5511999990004");
            inbound(channel, "5511999990004", "held");
            Thread.sleep(4500);
            assertEquals(1, receiver.received.size(), "paused webhook must not deliver");
            post("/api/v1/callbacks/" + id + "/resume", owner, null);
            assertNotNull(receiver.awaitCount(2, 15_000));
            assertEquals("MESSAGE_RECEIVED", JSON.readTree(receiver.received.get(1).body()).path("eventType").asText());
        }
    }

    @Test
    void secretsAreEncryptedAtRestAndNeverReadable() throws Exception {
        try (var receiver = new ReceiverStub()) {
            TenantId tenant = newTenant();
            JsonNode callback = register(tenant, receiver.url(), 2);
            String secret = callback.path("secret").asText(), id = callback.path("id").asText(), owner = dashToken(tenant, "OWNER");
            assertTrue(secret.startsWith("whsec_"));
            var row = jdbc.queryForMap("SELECT secret, secret_encrypted FROM messaging_core.callback_subscriptions WHERE id=?::uuid", id);
            assertNull(row.get("secret"));
            assertNotNull(row.get("secret_encrypted"));
            assertFalse(new String((byte[]) row.get("secret_encrypted")).contains(secret));
            for (String path : new String[] {"/api/v1/callbacks/" + id, "/api/v1/callbacks", "/api/v1/callbacks/" + id + "/deliveries"})
                assertFalse(get(path, owner).raw().contains(secret), path);
            var rotated = post("/api/v1/callbacks/" + id + "/rotate-secret", owner, null);
            assertNotEquals(secret, rotated.json().path("secret").asText());
            assertFalse(get("/api/v1/callbacks/" + id, owner).raw().contains(rotated.json().path("secret").asText()));
            // signature after rotation verifies with the new secret
            post("/api/v1/callbacks/" + id + "/test", owner, null);
            var hit = receiver.awaitCount(1, 15_000);
            assertNotNull(hit);
            assertTrue(WebhookSignature.verifyV2(rotated.json().path("secret").asText(), hit.headers().get("x-webhook-timestamp"), hit.headers().get("x-signature"), hit.body(), null,
                Duration.ofMinutes(5), Instant.now(), null).valid());
        }
    }

    @Test
    void callbacksAreTenantScoped() throws Exception {
        try (var receiver = new ReceiverStub()) {
            TenantId a = newTenant(), b = newTenant();
            String id = register(a, receiver.url(), 2).path("id").asText();
            String ownerB = dashToken(b, "OWNER");
            assertEquals(404, get("/api/v1/callbacks/" + id, ownerB).status());
            assertEquals(404, post("/api/v1/callbacks/" + id + "/pause", ownerB, null).status());
            assertEquals(404, post("/api/v1/callbacks/" + id + "/test", ownerB, null).status());
            assertEquals(404, post("/api/v1/callbacks/" + id + "/retry", ownerB, null).status());
            assertEquals(404, post("/api/v1/callbacks/" + id + "/rotate-secret", ownerB, null).status());
            assertEquals(404, call("PATCH", "/api/v1/callbacks/" + id, ownerB, "{\"description\":\"x\"}").status());
            assertEquals(404, get("/api/v1/callbacks/" + id + "/deliveries", ownerB).status());
            assertEquals(0, get("/api/v1/callbacks", ownerB).json().size());
            assertEquals(0, get("/api/v1/callbacks/deliveries", ownerB).json().size());
            // B cannot bind its webhook to A's integration either
            var integrationOfA = createIntegration(a, "crm-" + UUID.randomUUID().toString().substring(0, 8), "[\"messages:receive\",\"callbacks:receive\"]");
            var steal = post("/api/v1/callbacks", ownerB, "{\"url\":\"" + receiver.url() + "\",\"integrationId\":\"" + integrationOfA.path("integration").path("id").asText() + "\"}");
            assertEquals(404, steal.status());
            assertEquals("PAUSED", post("/api/v1/callbacks/" + id + "/pause", dashToken(a, "OWNER"), null).json().path("status").asText());
        }
    }

    @Test
    void urlAndPermissionGuards() throws Exception {
        TenantId tenant = newTenant();
        String owner = dashToken(tenant, "OWNER");
        for (String bad : new String[] {"http://169.254.169.254/latest", "ftp://x.example/y", "http://user:pass@example.com/h"}) {
            var response = post("/api/v1/callbacks", owner, "{\"url\":\"" + bad + "\"}");
            assertEquals(422, response.status(), bad);
            assertEquals("invalid_callback_url", response.json().path("code").asText());
        }
        assertEquals(422, post("/api/v1/callbacks", owner, "{\"url\":\"https://example.com/h\",\"contractVersion\":9}").status());
        assertEquals(403, post("/api/v1/callbacks", dashToken(tenant, "VIEWER"), "{\"url\":\"https://example.com/h\"}").status());
        assertEquals(403, post("/api/v1/callbacks", techToken(tenant, "messages:send"), "{\"url\":\"https://example.com/h\"}").status());
        var created = post("/api/v1/callbacks", owner, "{\"url\":\"https://example.com/h\"}");
        String id = created.json().path("id").asText();
        assertEquals(200, get("/api/v1/callbacks/" + id, dashToken(tenant, "VIEWER")).status());
        assertEquals(403, post("/api/v1/callbacks/" + id + "/pause", dashToken(tenant, "VIEWER"), null).status());
        // upgrade only, never downgrade
        assertEquals(2, call("PATCH", "/api/v1/callbacks/" + id, owner, "{\"contractVersion\":2}").json().path("contractVersion").asInt());
        assertEquals(422, call("PATCH", "/api/v1/callbacks/" + id, owner, "{\"contractVersion\":1}").status());
        assertEquals(400, get("/api/v1/callbacks?status=BOGUS", owner).status());
    }

    private java.util.Set<String> actions(TenantId tenant) {
        return new java.util.HashSet<>(jdbc.queryForList("SELECT DISTINCT action FROM messaging_core.audit_events WHERE tenant_id=?", String.class, tenant.value()));
    }
}
