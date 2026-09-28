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
import org.junit.jupiter.api.Test;

/**
 * The acceptance scenario: message received -> event persisted -> signed webhook -> the AI agent verifies and replies
 * through the API -> everything visible in the dashboard endpoints and the audit trail.
 */
class AiAgentFlowIT extends ApiIT {
    @Test
    void agentCanReceiveVerifyReplyAndEverythingIsTraceable() throws Exception {
        try (var receiver = new ReceiverStub()) {
            TenantId tenant = newTenant();
            String owner = dashToken(tenant, "OWNER");

            // 1. operator creates the AI-agent integration (preset scopes) and binds a webhook to it
            var created = post("/api/v1/integrations", owner, "{\"slug\":\"agente-exemplo\",\"name\":\"Agente Exemplo\",\"integrationType\":\"AI_AGENT\",\"preset\":\"AI_AGENT\"}");
            assertEquals(201, created.status());
            String integrationId = created.json().path("integration").path("id").asText();
            var callback = post("/api/v1/callbacks", owner, "{\"url\":\"" + receiver.url() + "\",\"integrationId\":\"" + integrationId + "\",\"description\":\"Agent inbox\"}");
            assertEquals(201, callback.status());
            assertEquals(2, callback.json().path("contractVersion").asInt());
            String secret = callback.json().path("secret").asText();

            // 2. the agent obtains a token and reads /integrations/me
            String token = integrationToken(created.json());
            var me = get("/api/v1/integrations/me", token);
            assertEquals(200, me.status());
            assertEquals("agente-exemplo", me.json().path("slug").asText());
            assertFalse(me.json().path("scopes").toString().contains("channels:manage"));

            // 3. a customer writes in (the contact was allowed by the operator earlier)
            ChannelIdentity channel = connectedChannel(tenant);
            allowedContact(tenant, "5511999999999");
            receiveInbound.receive(channel.id(), "wamid-agent-1", "5511999999999", "Preciso de ajuda");

            // 4. the signed event arrives and verifies
            var hit = receiver.awaitCount(1, 15_000);
            assertNotNull(hit);
            assertTrue(WebhookSignature.verifyV2(secret, hit.headers().get("x-webhook-timestamp"), hit.headers().get("x-signature"), hit.body(), hit.headers().get("x-webhook-id"),
                Duration.ofMinutes(5), Instant.now(), new WebhookSignature.InMemoryReplayGuard(Duration.ofMinutes(10))).valid());
            JsonNode event = JSON.readTree(hit.body());
            assertEquals(integrationId, event.path("integrationId").asText());
            assertEquals("MESSAGE_RECEIVED", event.path("eventType").asText());
            String eventId = event.path("eventId").asText();
            String to = event.path("contact").path("externalId").asText();

            // 5. the agent replies through the API, idempotently keyed by the event id; a webhook retry does not double-send
            String reply = "{\"channelIdentityId\":\"" + event.path("channel").path("id").asText() + "\",\"to\":\"" + to + "\",\"text\":\"Claro, como posso ajudar?\"}";
            var sent = call("POST", "/api/v1/messages", token, reply, "Idempotency-Key", eventId);
            assertEquals(202, sent.status());
            var again = call("POST", "/api/v1/messages", token, reply, "Idempotency-Key", eventId);
            assertEquals(sent.json().path("id").asText(), again.json().path("id").asText());
            assertEquals(200, post("/api/v1/integrations/heartbeat", token, null).status());
            assertEquals(200, get("/api/v1/messages/inbound?contactId=" + event.path("contact").path("id").asText(), token).status());

            // 6. dashboard sees it: integration activity, deliveries, audit with integration + request ids
            var view = get("/api/v1/integrations/" + integrationId, owner).json();
            assertTrue(view.path("eventCount").asLong() >= 3);
            assertFalse(view.path("lastSeenAt").isNull());
            var integrationEvents = get("/api/v1/integrations/" + integrationId + "/events", owner).json();
            assertTrue(integrationEvents.toString().contains("HEARTBEAT"));
            assertTrue(integrationEvents.toString().contains("INTEGRATION_TOKEN_ISSUED"));
            String callbackId = callback.json().path("id").asText();
            await(() -> "DONE".equals(get("/api/v1/callbacks/" + callbackId + "/deliveries", owner).json().path(0).path("status").asText()), 5000);
            assertEquals("DONE", get("/api/v1/callbacks/" + callbackId + "/deliveries", owner).json().path(0).path("status").asText());

            var audit = get("/api/v1/audit-events?integrationId=" + integrationId + "&size=100", owner).json();
            String actions = audit.toString();
            assertTrue(actions.contains("MESSAGE_SEND_REQUESTED"), actions);
            assertTrue(actions.contains("INTEGRATION_TOKEN_ISSUED"));
            for (JsonNode row : audit) assertFalse(row.path("requestId").asText().isBlank(), "every audit row is traceable: " + row);
            assertFalse(actions.contains("Claro, como posso ajudar?"));
            assertFalse(actions.contains(secret));
            assertFalse(actions.contains(created.json().path("clientSecret").asText()));
        }
    }

    @Test
    void integrationWithoutReceiveScopesGetsNoEventsUntilScopesAreGranted() throws Exception {
        try (var receiver = new ReceiverStub()) {
            TenantId tenant = newTenant();
            String owner = dashToken(tenant, "OWNER");
            var created = createIntegration(tenant, "crm-" + java.util.UUID.randomUUID().toString().substring(0, 8), "[\"messages:send\"]");
            String integrationId = created.path("integration").path("id").asText();
            assertEquals(201, post("/api/v1/callbacks", owner, "{\"url\":\"" + receiver.url() + "\",\"integrationId\":\"" + integrationId + "\"}").status());
            ChannelIdentity channel = connectedChannel(tenant);
            allowedContact(tenant, "5511977770001");
            receiveInbound.receive(channel.id(), "w-1", "5511977770001", "first");
            Thread.sleep(3500);
            assertEquals(0, receiver.received.size(), "missing messages:receive/callbacks:receive => no delivery");

            assertEquals(200, call("PATCH", "/api/v1/integrations/" + integrationId, owner, "{\"requestedScopes\":[\"messages:send\",\"messages:receive\",\"callbacks:receive\"]}").status());
            receiveInbound.receive(channel.id(), "w-2", "5511977770001", "second");
            assertNotNull(receiver.awaitCount(1, 15_000));
            assertEquals(1, receiver.received.size());

            // disabling the integration stops delivery again
            post("/api/v1/integrations/" + integrationId + "/disable", owner, null);
            receiveInbound.receive(channel.id(), "w-3", "5511977770001", "third");
            Thread.sleep(3500);
            assertEquals(1, receiver.received.size());
        }
    }
}
