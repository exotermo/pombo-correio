package io.messager.core.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.actuate.health.CompositeHealth;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthComponent;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operation health for the dashboard. Platform components are reported as status only (no global counters, so one tenant
 * cannot infer another's volume); the numbers are strictly this tenant's own.
 */
@RestController
@RequestMapping("/api/v1/system")
public class SystemHealthController {
    private final HealthEndpoint health;
    private final JdbcTemplate jdbc;

    public SystemHealthController(HealthEndpoint health, JdbcTemplate jdbc) { this.health = health; this.jdbc = jdbc; }

    @GetMapping("/health")
    @Operation(summary = "Operation health", description = "Human dashboard tokens with system:read. Overall/platform status plus this tenant's channel, webhook and integration health.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Health snapshot"), @ApiResponse(responseCode = "401", description = "unauthorized", content = @Content),
        @ApiResponse(responseCode = "403", description = "forbidden", content = @Content)})
    public Map<String, Object> health(@AuthenticationPrincipal Jwt jwt) {
        UUID tenant = TokenClaims.tenantUuid(jwt);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, String> platform = new LinkedHashMap<>();
        List<String> degraded = new ArrayList<>();
        boolean down = false;
        HealthComponent descriptor = health.health();
        if (descriptor instanceof CompositeHealth composite) {
            for (var entry : composite.getComponents().entrySet()) {
                if (!(entry.getValue() instanceof Health component)) continue;
                platform.put(entry.getKey(), component.getStatus().getCode());
                if ("DOWN".equals(component.getStatus().getCode())) down = true;
                Object note = component.getDetails().get("degraded");
                if (note != null) degraded.add(entry.getKey() + ": " + note);
            }
        }
        out.put("status", down ? "DOWN" : degraded.isEmpty() ? "UP" : "DEGRADED");
        out.put("checkedAt", Instant.now());
        out.put("platform", platform);
        out.put("degraded", degraded);
        out.put("tenant", tenantSnapshot(tenant));
        return out;
    }

    private Map<String, Object> tenantSnapshot(UUID tenant) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("channels", counts("SELECT status, count(*) FROM messaging_core.channel_identities WHERE tenant_id=? GROUP BY status", tenant));
        snapshot.put("integrations", counts("SELECT status, count(*) FROM messaging_core.integrations WHERE tenant_id=? GROUP BY status", tenant));
        snapshot.put("integrationsStale", jdbc.queryForObject("SELECT count(*) FROM messaging_core.integrations WHERE tenant_id=? AND status='ACTIVE' AND (last_seen_at IS NULL OR last_seen_at < now() - interval '10 minutes')", Long.class, tenant));
        snapshot.put("callbacks", counts("SELECT status, count(*) FROM messaging_core.callback_subscriptions WHERE tenant_id=? GROUP BY status", tenant));
        snapshot.put("deliveries", counts("SELECT CASE WHEN d.status IN ('PENDING','RETRY','CLAIMED','RUNNING') THEN 'PENDING' WHEN d.status IN ('DEAD','FAILED') THEN 'DEAD' ELSE d.status END, count(*) "
            + "FROM messaging_core.callback_deliveries d JOIN messaging_core.callback_subscriptions s ON s.id=d.callback_subscription_id WHERE s.tenant_id=? AND d.created_at > now() - interval '7 days' GROUP BY 1", tenant));
        snapshot.put("failedMessages24h", jdbc.queryForObject("SELECT count(*) FROM messaging_core.outbound_messages WHERE tenant_id=? AND status='FAILED' AND created_at > now() - interval '24 hours'", Long.class, tenant));
        var last = jdbc.queryForObject("SELECT (SELECT max(m.received_at) FROM messaging_core.inbound_messages m JOIN messaging_core.conversations c ON c.id=m.conversation_id WHERE c.tenant_id=?), "
            + "(SELECT max(created_at) FROM messaging_core.outbound_messages WHERE tenant_id=?)", (rs, n) -> new java.sql.Timestamp[] {rs.getTimestamp(1), rs.getTimestamp(2)}, tenant, tenant);
        snapshot.put("lastInboundAt", last[0] == null ? null : last[0].toInstant());
        snapshot.put("lastOutboundAt", last[1] == null ? null : last[1].toInstant());
        return snapshot;
    }

    private Map<String, Long> counts(String sql, UUID tenant) {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.query(sql, rs -> { out.put(rs.getString(1), rs.getLong(2)); }, tenant);
        return out;
    }
}
