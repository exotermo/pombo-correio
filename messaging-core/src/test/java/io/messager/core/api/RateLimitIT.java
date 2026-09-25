package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.TenantId;
import io.messager.core.support.ApiIT;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = {
    "messaging.rate-limit.tenant-per-minute=40",
    "messaging.rate-limit.integration-admin-per-minute=2",
    "messaging.rate-limit.heartbeat-per-minute=2",
    "messaging.rate-limit.messages-per-minute=4",
    "messaging.rate-limit.channel-per-minute=2"
})
class RateLimitIT extends ApiIT {
    private static void assertRateLimited(Resp response) {
        assertEquals(429, response.status());
        assertEquals("rate_limited", response.json().path("code").asText());
        assertEquals("too many requests", response.json().path("message").asText());
        long retryAfter = Long.parseLong(response.header("Retry-After"));
        assertTrue(retryAfter >= 1 && retryAfter <= 30, "Retry-After=" + retryAfter);
        assertNotNull(response.header("X-Request-Id"));
    }

    @Test
    void integrationAdministrationAndHeartbeatAreThrottledPerTenantAndIntegration() {
        TenantId tenant = newTenant(), other = newTenant();
        String owner = dashToken(tenant, "OWNER");
        String slugBase = UUID.randomUUID().toString().substring(0, 6);
        var first = post("/api/v1/integrations", owner, "{\"slug\":\"a" + slugBase + "\",\"name\":\"a\",\"integrationType\":\"CUSTOM\",\"requestedScopes\":[\"messages:send\"]}");
        assertEquals(201, first.status());
        assertEquals(201, post("/api/v1/integrations", owner, "{\"slug\":\"b" + slugBase + "\",\"name\":\"b\",\"integrationType\":\"CUSTOM\"}").status());
        assertRateLimited(post("/api/v1/integrations", owner, "{\"slug\":\"c" + slugBase + "\",\"name\":\"c\",\"integrationType\":\"CUSTOM\"}"));
        // another tenant is unaffected
        assertEquals(201, post("/api/v1/integrations", dashToken(other, "OWNER"), "{\"slug\":\"a" + slugBase + "\",\"name\":\"a\",\"integrationType\":\"CUSTOM\"}").status());

        String token = integrationToken(first.json());
        assertEquals(200, post("/api/v1/integrations/heartbeat", token, null).status());
        assertEquals(200, post("/api/v1/integrations/heartbeat", token, null).status());
        assertRateLimited(post("/api/v1/integrations/heartbeat", token, null));
    }

    @Test
    void messageSendingIsLimitedPerChannelThenPerTenant() {
        TenantId tenant = newTenant();
        ChannelIdentity one = connectedChannel(tenant), two = connectedChannel(tenant);
        String token = techToken(tenant, "messages:send");
        String bodyOne = "{\"channelIdentityId\":\"" + one.id().value() + "\",\"to\":\"5511900001111\",\"text\":\"x\"}";
        String bodyTwo = "{\"channelIdentityId\":\"" + two.id().value() + "\",\"to\":\"5511900001111\",\"text\":\"x\"}";
        assertEquals(202, post("/api/v1/messages", token, bodyOne).status());
        assertEquals(202, post("/api/v1/messages", token, bodyOne).status());
        var channelLimited = post("/api/v1/messages", token, bodyOne);
        assertEquals(429, channelLimited.status(), "channel limit of 2/min");
        assertNotNull(channelLimited.header("Retry-After"));
        assertEquals(202, post("/api/v1/messages", token, bodyTwo).status(), "another channel is independent");
        // tenant-level endpoint limit is 4/min in total, counting the request the channel limit rejected
        assertRateLimited(post("/api/v1/messages", token, bodyTwo));
    }

    @Test
    void tenantWideLimitIsolatesTenants() {
        TenantId noisy = newTenant(), quiet = newTenant();
        String noisyToken = techToken(noisy, "channels:manage"), quietToken = techToken(quiet, "channels:manage");
        int limited = 0;
        for (int i = 0; i < 45; i++) if (get("/api/v1/channels", noisyToken).status() == 429) limited++;
        assertTrue(limited >= 4, "requests beyond 40/min are rejected, got " + limited);
        assertEquals(200, get("/api/v1/channels", quietToken).status());
    }

    @Test
    void healthEndpointsAreNeverThrottled() {
        for (int i = 0; i < 60; i++) assertNotEquals(429, get("/actuator/health", null).status());
    }
}
