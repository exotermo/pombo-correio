package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import io.messager.core.support.ApiIT;
import org.junit.jupiter.api.Test;

/** The SPA is a different origin: it can only read pagination/correlation headers that CORS explicitly exposes. */
class CorsAndPaginationIT extends ApiIT {
    @Test
    void browsersCanReadPaginationAndCorrelationHeaders() {
        var response = call("GET", "/api/v1/integrations", dashToken(newTenant(), "OWNER"), null, "Origin", "http://localhost:5173");
        assertEquals(200, response.status());
        String exposed = response.header("Access-Control-Expose-Headers");
        assertNotNull(exposed, "the SPA origin must receive Access-Control-Expose-Headers");
        for (String header : new String[] {"X-Total-Count", "X-Page", "X-Page-Size", "X-Request-Id", "Retry-After"}) assertTrue(exposed.contains(header), exposed);
        assertEquals("http://localhost:5173", response.header("Access-Control-Allow-Origin"));
        assertEquals("true", response.header("Access-Control-Allow-Credentials"));
    }

    @Test
    void unknownOriginsGetNoCorsGrant() {
        var response = call("GET", "/api/v1/integrations", dashToken(newTenant(), "OWNER"), null, "Origin", "https://evil.example");
        assertNull(response.header("Access-Control-Allow-Origin"));
    }

    @Test
    void preflightAllowsTheIdempotencyAndRequestIdHeaders() {
        var preflight = call("OPTIONS", "/api/v1/messages", null, null, "Origin", "http://localhost:5173", "Access-Control-Request-Method", "POST",
            "Access-Control-Request-Headers", "authorization,content-type,idempotency-key,x-request-id");
        assertEquals(200, preflight.status());
        String allowed = preflight.header("Access-Control-Allow-Headers").toLowerCase();
        assertTrue(allowed.contains("idempotency-key") && allowed.contains("x-request-id"), allowed);
    }
}
