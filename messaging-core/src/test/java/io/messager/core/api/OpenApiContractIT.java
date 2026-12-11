package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.messager.core.support.ApiIT;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The published OpenAPI document is a contract: every endpoint is described, versioned and documents the shared error envelope. */
class OpenApiContractIT extends ApiIT {
    private JsonNode docs() {
        var response = get("/v3/api-docs", null);
        assertEquals(200, response.status());
        try {
            // Exported for the CI "OpenAPI validation" step (redocly lint) and for release artifacts.
            var target = java.nio.file.Path.of("target", "openapi.json");
            java.nio.file.Files.createDirectories(target.getParent());
            java.nio.file.Files.writeString(target, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(response.json()));
        } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        return response.json();
    }

    @Test
    void everyRequiredEndpointIsDocumented() {
        JsonNode paths = docs().path("paths");
        Map<String, List<String>> required = Map.ofEntries(
            Map.entry("/api/v1/integrations", List.of("post", "get")),
            Map.entry("/api/v1/integrations/{id}", List.of("get", "patch")),
            Map.entry("/api/v1/integrations/me", List.of("get")),
            Map.entry("/api/v1/integrations/{id}/enable", List.of("post")),
            Map.entry("/api/v1/integrations/{id}/disable", List.of("post")),
            Map.entry("/api/v1/integrations/{id}/revoke", List.of("post")),
            Map.entry("/api/v1/integrations/{id}/rotate-secret", List.of("post")),
            Map.entry("/api/v1/integrations/{id}/events", List.of("get")),
            Map.entry("/api/v1/integrations/heartbeat", List.of("post")),
            Map.entry("/api/v1/callbacks", List.of("get", "post")),
            Map.entry("/api/v1/callbacks/{id}", List.of("get", "patch")),
            Map.entry("/api/v1/callbacks/{id}/test", List.of("post")),
            Map.entry("/api/v1/callbacks/{id}/retry", List.of("post")),
            Map.entry("/api/v1/callbacks/{id}/pause", List.of("post")),
            Map.entry("/api/v1/callbacks/{id}/resume", List.of("post")),
            Map.entry("/api/v1/callbacks/{id}/rotate-secret", List.of("post")),
            Map.entry("/api/v1/callbacks/{id}/deliveries", List.of("get")),
            Map.entry("/api/v1/callbacks/deliveries", List.of("get")),
            Map.entry("/api/v1/callbacks/deliveries/{deliveryId}/attempts", List.of("get")),
            Map.entry("/api/v1/messages", List.of("post")),
            Map.entry("/api/v1/messages/inbound", List.of("get")),
            Map.entry("/api/v1/messages/{messageId}", List.of("get")),
            Map.entry("/api/v1/dashboard-users", List.of("get")),
            Map.entry("/api/v1/dashboard-users/invite", List.of("post")),
            Map.entry("/api/v1/dashboard-users/{id}/role", List.of("patch")),
            Map.entry("/api/v1/dashboard-users/{id}/disable", List.of("post")),
            Map.entry("/api/v1/dashboard-users/{id}/enable", List.of("post")),
            Map.entry("/api/v1/dashboard-users/{id}", List.of("delete")),
            Map.entry("/api/v1/dashboard-users/sessions", List.of("get")),
            Map.entry("/api/v1/dashboard-users/sessions/revoke-all", List.of("post")),
            Map.entry("/api/v1/dashboard-auth/logout-all", List.of("post")),
            Map.entry("/api/v1/audit-events", List.of("get")),
            Map.entry("/api/v1/audit-events/export", List.of("get")),
            Map.entry("/api/v1/system/health", List.of("get")),
            Map.entry("/api/v1/channels", List.of("get", "post")),
            Map.entry("/api/v1/channels/{channelId}/cancel", List.of("post")),
            Map.entry("/api/v1/channels/{channelId}/repair", List.of("post")),
            Map.entry("/api/v1/groups", List.of("get", "post")),
            Map.entry("/api/v1/printers", List.of("get", "post")),
            Map.entry("/oauth/token", List.of("post")));
        List<String> missing = new ArrayList<>();
        required.forEach((path, methods) -> methods.forEach(method -> { if (!paths.path(path).has(method)) missing.add(method.toUpperCase() + " " + path); }));
        assertTrue(missing.isEmpty(), "undocumented endpoints: " + missing);
    }

    @Test
    void everyOperationHasSummaryAndTheSharedErrorContract() {
        JsonNode docs = docs();
        JsonNode paths = docs.path("paths");
        assertTrue(docs.path("components").path("schemas").has("ErrorResponse"), docs.path("components").toString().substring(0, Math.min(400, docs.path("components").toString().length())));
        assertTrue(docs.path("components").path("securitySchemes").has("bearerAuth"));
        List<String> problems = new ArrayList<>();
        for (Iterator<Map.Entry<String, JsonNode>> it = paths.fields(); it.hasNext(); ) {
            var entry = it.next();
            String path = entry.getKey();
            if (!path.startsWith("/api/v1/") && !path.equals("/oauth/token")) continue;
            for (Iterator<Map.Entry<String, JsonNode>> ops = entry.getValue().fields(); ops.hasNext(); ) {
                var op = ops.next();
                String id = op.getKey().toUpperCase() + " " + path;
                JsonNode operation = op.getValue();
                if (operation.path("summary").asText().isBlank()) problems.add(id + ": no summary");
                JsonNode responses = operation.path("responses");
                for (String code : new String[] {"429", "500"}) if (!responses.has(code)) problems.add(id + ": no " + code);
                boolean protectedRoute = !path.startsWith("/api/v1/admin/") && !path.startsWith("/api/v1/dashboard-auth/") || path.equals("/api/v1/dashboard-auth/me")
                    || path.equals("/api/v1/dashboard-auth/invitations") || path.equals("/api/v1/dashboard-auth/logout-all");
                if (protectedRoute && !path.equals("/oauth/token")) for (String code : new String[] {"401", "403"}) if (!responses.has(code)) problems.add(id + ": no " + code);
                if (path.contains("{") && !responses.has("404")) problems.add(id + ": no 404");
                if (operation.has("requestBody") && !responses.has("400")) problems.add(id + ": no 400");
                for (Iterator<Map.Entry<String, JsonNode>> rs = responses.fields(); rs.hasNext(); ) {
                    var r = rs.next();
                    if (r.getKey().matches("4\\d\\d|5\\d\\d") && !r.getValue().path("headers").has("X-Request-Id")) problems.add(id + ": " + r.getKey() + " lacks X-Request-Id header");
                }
                if (responses.has("429") && !responses.path("429").path("headers").has("Retry-After")) problems.add(id + ": 429 lacks Retry-After");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void examplesAndConventionsAreDocumented() {
        JsonNode paths = docs().path("paths");
        for (String[] endpoint : new String[][] {{"/api/v1/integrations", "post", "201"}, {"/api/v1/callbacks", "post", "201"}, {"/api/v1/messages", "post", "202"}}) {
            JsonNode response = paths.path(endpoint[0]).path(endpoint[1]).path("responses").path(endpoint[2]);
            assertTrue(response.toString().contains("example"), endpoint[0] + " should carry a response example");
        }
        for (String status : new String[] {"409", "422"}) assertTrue(paths.path("/api/v1/integrations").path("post").path("responses").has(status), "integrations POST documents " + status);
        assertTrue(paths.path("/api/v1/messages").path("post").path("responses").has("422"));
        assertTrue(paths.path("/api/v1/messages").path("post").path("responses").has("409"));
        assertTrue(paths.path("/api/v1/channels").path("post").path("responses").has("502"));
        // uniform pagination parameters and headers on lists
        JsonNode list = paths.path("/api/v1/integrations").path("get");
        List<String> params = new ArrayList<>();
        list.path("parameters").forEach(p -> params.add(p.path("name").asText()));
        assertTrue(params.containsAll(List.of("page", "size", "sort")), params.toString());
        assertTrue(list.path("responses").path("200").path("headers").has("X-Total-Count"));
        // Idempotency-Key is a documented header of message sending
        List<String> sendHeaders = new ArrayList<>();
        paths.path("/api/v1/messages").path("post").path("parameters").forEach(p -> { if ("header".equals(p.path("in").asText())) sendHeaders.add(p.path("name").asText()); });
        assertTrue(sendHeaders.contains("Idempotency-Key"), sendHeaders.toString());
        // versioned by path
        paths.fieldNames().forEachRemaining(p -> assertTrue(p.startsWith("/api/v1/") || p.equals("/oauth/token") || p.startsWith("/internal/") || p.startsWith("/webhooks/"), "unversioned path " + p));
        assertEquals(200, get("/swagger-ui/index.html", null).status());
    }
}
