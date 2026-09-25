package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.domain.TenantId;
import io.messager.core.support.ApiIT;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RequestIdIT extends ApiIT {
    @Test
    void validClientRequestIdIsPropagatedEvenOnErrors() {
        String id = UUID.randomUUID().toString();
        var response = call("GET", "/api/v1/channels", null, null, "X-Request-Id", id);
        assertEquals(401, response.status());
        assertEquals(id, response.header("X-Request-Id"));
    }

    @Test
    void missingRequestIdIsGenerated() {
        var response = get("/actuator/health", null);
        assertNotNull(response.header("X-Request-Id"));
        assertDoesNotThrow(() -> UUID.fromString(response.header("X-Request-Id")));
    }

    @Test
    void malformedRequestIdsAreReplaced() {
        String[] invalid = {"abc", "x".repeat(300), "not-a-uuid-at-all-not-a-uuid-at-all!!", UUID.randomUUID() + "-extra", " ", "1234"};
        for (String bad : invalid) {
            var response = call("GET", "/actuator/health", null, null, "X-Request-Id", bad);
            String returned = response.header("X-Request-Id");
            assertNotEquals(bad, returned, "should not echo " + bad);
            assertDoesNotThrow(() -> UUID.fromString(returned));
        }
    }

    @Test
    void auditEventsCarryTheRequestId() {
        TenantId tenant = newTenant();
        String id = UUID.randomUUID().toString();
        var created = call("POST", "/api/v1/channels", techToken(tenant, "channels:manage"), "{\"channelType\":\"WHATSAPP\"}", "X-Request-Id", id);
        assertEquals(200, created.status());
        var events = get("/api/v1/audit-events", techToken(tenant, "audit:read")).json();
        assertEquals(id, events.get(0).path("requestId").asText());
        assertEquals("SUCCESS", events.get(0).path("result").asText());
        assertFalse(events.get(0).path("ip").asText().isBlank());
    }
}
