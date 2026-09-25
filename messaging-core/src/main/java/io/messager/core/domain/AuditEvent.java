package io.messager.core.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Immutable tenant-scoped trace record. Audit events are append-only (also enforced by a database
 * trigger). {@code requestId}, {@code ip} and {@code integrationId} default to null here and are
 * filled from the current request by the store, so call sites only state what happened.
 * Never put secrets, tokens, passwords or full payloads in {@code details}/{@code error}.
 */
public record AuditEvent(UUID id, TenantId tenantId, String action, String resourceType,
                         String resourceId, String actorId, String details, Instant createdAt,
                         String integrationId, String result, String requestId, String ip, String error) {
    public static final String SUCCESS = "SUCCESS";
    public static final String FAILURE = "FAILURE";
    public static final String DENIED = "DENIED";

    public AuditEvent {
        if (id == null || tenantId == null || action == null || resourceType == null || createdAt == null)
            throw new IllegalArgumentException("audit event required fields are missing");
        if (result == null) result = SUCCESS;
    }

    public AuditEvent(UUID id, TenantId tenantId, String action, String resourceType, String resourceId,
                      String actorId, String details, Instant createdAt) {
        this(id, tenantId, action, resourceType, resourceId, actorId, details, createdAt, null, SUCCESS, null, null, null);
    }

    public static AuditEvent of(TenantId tenantId, String action, String resourceType,
                                String resourceId, String actorId, String details) {
        return new AuditEvent(UUID.randomUUID(), tenantId, action, resourceType, resourceId, actorId,
            details == null ? "" : details, Instant.now());
    }

    public static AuditEvent outcome(TenantId tenantId, String action, String resourceType, String resourceId,
                                     String actorId, String details, String result, String error) {
        return new AuditEvent(UUID.randomUUID(), tenantId, action, resourceType, resourceId, actorId,
            details == null ? "" : details, Instant.now(), null, result, null, null, error);
    }

    public AuditEvent withIntegration(String integrationId) {
        return new AuditEvent(id, tenantId, action, resourceType, resourceId, actorId, details, createdAt,
            integrationId, result, requestId, ip, error);
    }
}
