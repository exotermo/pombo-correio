package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.TenantId;
import io.messager.core.support.ApiIT;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MessagingApiIT extends ApiIT {
    private static String body(ChannelIdentity channel, String to, String text) {
        return "{\"channelIdentityId\":\"" + channel.id().value() + "\",\"to\":\"" + to + "\",\"text\":\"" + text + "\"}";
    }

    @Test
    void idempotencyKeyReplaysAndIsScopedPerTenant() {
        TenantId a = newTenant(), b = newTenant();
        ChannelIdentity channelA = connectedChannel(a), channelB = connectedChannel(b);
        String tokenA = techToken(a, "messages:send", "messages:read"), tokenB = techToken(b, "messages:send", "messages:read");
        String key = "order-" + UUID.randomUUID();

        var first = call("POST", "/api/v1/messages", tokenA, body(channelA, "5511900000001", "hello"), "Idempotency-Key", key);
        assertEquals(202, first.status());
        assertNull(first.header("Idempotency-Replayed"));
        var replay = call("POST", "/api/v1/messages", tokenA, body(channelA, "5511900000001", "hello"), "Idempotency-Key", key);
        assertEquals(202, replay.status());
        assertEquals("true", replay.header("Idempotency-Replayed"));
        assertEquals(first.json().path("id").asText(), replay.json().path("id").asText());

        var reuse = call("POST", "/api/v1/messages", tokenA, body(channelA, "5511900000001", "different"), "Idempotency-Key", key);
        assertEquals(422, reuse.status());
        assertEquals("idempotency_key_reuse", reuse.json().path("code").asText());

        // the SAME key from another tenant is an independent, brand-new message (no collision, no leak of A's id)
        var other = call("POST", "/api/v1/messages", tokenB, body(channelB, "5511900000001", "hello"), "Idempotency-Key", key);
        assertEquals(202, other.status());
        assertNotEquals(first.json().path("id").asText(), other.json().path("id").asText());
        assertEquals(404, get("/api/v1/messages/" + first.json().path("id").asText(), tokenB).status());
        assertEquals(200, get("/api/v1/messages/" + first.json().path("id").asText(), tokenA).status());

        // legacy body field keeps working and must agree with the header when both are sent
        var legacy = post("/api/v1/messages", tokenA, "{\"channelIdentityId\":\"" + channelA.id().value() + "\",\"to\":\"5511900000002\",\"text\":\"x\",\"clientMessageId\":\"legacy-1\"}");
        assertEquals(202, legacy.status());
        assertEquals(400, call("POST", "/api/v1/messages", tokenA, "{\"channelIdentityId\":\"" + channelA.id().value() + "\",\"to\":\"5511900000002\",\"text\":\"x\",\"clientMessageId\":\"one\"}", "Idempotency-Key", "two").status());
        assertEquals(400, call("POST", "/api/v1/messages", tokenA, body(channelA, "5511900000001", "x"), "Idempotency-Key", "bad key with spaces").status());
    }

    @Test
    void sendRequiresScopeChannelOwnershipAndConnection() {
        TenantId a = newTenant(), b = newTenant();
        ChannelIdentity channelA = connectedChannel(a);
        assertEquals(403, post("/api/v1/messages", techToken(a, "messages:read"), body(channelA, "5511900000003", "x")).status());
        assertEquals(404, post("/api/v1/messages", techToken(b, "messages:send"), body(channelA, "5511900000003", "x")).status());
        ChannelIdentity pending = channelRepository.save(io.messager.core.domain.ChannelIdentity.pendingPairing(a, io.messager.core.domain.ChannelType.WHATSAPP));
        var notConnected = post("/api/v1/messages", techToken(a, "messages:send"), body(pending, "5511900000003", "x"));
        assertEquals(409, notConnected.status());
        assertEquals("channel_not_connected", notConnected.json().path("code").asText());
        assertEquals(400, post("/api/v1/messages", techToken(a, "messages:send"), "{\"to\":\"x\"}").status());
    }

    @Test
    void integrationsMayOnlyMessageAllowedContactsAndSendsAreAudited() {
        TenantId tenant = newTenant();
        ChannelIdentity channel = connectedChannel(tenant);
        var created = createIntegration(tenant, "agent-" + UUID.randomUUID().toString().substring(0, 8), "[\"messages:send\",\"messages:read\"]");
        String token = integrationToken(created);

        var unknown = post("/api/v1/messages", token, body(channel, "5511900000004", "hi"));
        assertEquals(422, unknown.status());
        assertEquals("contact_not_allowed", unknown.json().path("code").asText());
        contactRepository.findOrCreate(tenant, io.messager.core.domain.ChannelType.WHATSAPP, "5511900000005"); // exists but not allowed
        assertEquals(422, post("/api/v1/messages", token, body(channel, "5511900000005", "hi")).status());

        allowedContact(tenant, "5511900000006");
        var sent = post("/api/v1/messages", token, body(channel, "5511900000006", "hi there"));
        assertEquals(202, sent.status());
        String messageId = sent.json().path("id").asText();
        assertEquals(200, get("/api/v1/messages/" + messageId, token).status());

        var audit = get("/api/v1/audit-events?action=MESSAGE_SEND_REQUESTED", dashToken(tenant, "VIEWER")).json();
        assertEquals(1, audit.size());
        assertEquals(created.path("integration").path("id").asText(), audit.get(0).path("integrationId").asText());
        assertEquals(messageId, audit.get(0).path("resourceId").asText());
        assertFalse(audit.get(0).path("details").asText().contains("hi there"), "message text must not be audited");
        String sentIntegration = jdbc.queryForObject("SELECT integration_id::text FROM messaging_core.outbound_messages WHERE id=?::uuid", String.class, messageId);
        assertEquals(created.path("integration").path("id").asText(), sentIntegration);

        // an integration without messages:send is refused
        var readOnly = integrationToken(createIntegration(tenant, "ro-" + UUID.randomUUID().toString().substring(0, 8), "[\"messages:read\"]"));
        assertEquals(403, post("/api/v1/messages", readOnly, body(channel, "5511900000006", "x")).status());
    }

    @Test
    void inboundListIsPaginatedFilteredAndTenantScoped() {
        TenantId a = newTenant(), b = newTenant();
        ChannelIdentity channel = connectedChannel(a);
        allowedContact(a, "5511900000007");
        for (int i = 0; i < 3; i++) receiveInbound.receive(channel.id(), "m-" + i + "-" + UUID.randomUUID(), "5511900000007", "text " + i);
        String reader = techToken(a, "messages:read");

        var page = get("/api/v1/messages/inbound?size=2", reader);
        assertEquals(200, page.status());
        assertEquals(2, page.json().size());
        assertEquals("3", page.header("X-Total-Count"));
        JsonNode first = page.json().get(0);
        assertEquals(channel.id().value().toString(), first.path("channel").path("id").asText());
        assertEquals("WHATSAPP", first.path("channel").path("type").asText());
        assertEquals("5511900000007", first.path("contact").path("externalId").asText());
        assertEquals("text 2", first.path("text").asText(), "newest first");
        assertEquals(1, get("/api/v1/messages/inbound?size=2&page=1", reader).json().size());
        assertEquals(0, get("/api/v1/messages/inbound?channelId=" + UUID.randomUUID(), reader).json().size());
        assertEquals(400, get("/api/v1/messages/inbound?since=yesterday", reader).status());

        assertEquals(0, get("/api/v1/messages/inbound", techToken(b, "messages:read")).json().size());
        var integrationNoRead = integrationToken(createIntegration(a, "nr-" + UUID.randomUUID().toString().substring(0, 8), "[\"messages:send\"]"));
        assertEquals(403, get("/api/v1/messages/inbound", integrationNoRead).status());
    }
}
