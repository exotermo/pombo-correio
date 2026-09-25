package io.messager.core.api;

import io.messager.core.application.AuditEventRepository;
import io.messager.core.domain.AuditEvent;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/** Records an administrative change for the token's tenant/actor; request id, ip and integration are added by the store. */
@Component
public class AuditRecorder {
    private final AuditEventRepository audit;

    public AuditRecorder(AuditEventRepository audit) { this.audit = audit; }

    public void record(Jwt jwt, String action, String resourceType, Object resourceId, String details) {
        audit.append(AuditEvent.of(TokenClaims.tenant(jwt), action, resourceType,
            resourceId == null ? null : resourceId.toString(), TokenClaims.actor(jwt), details));
    }
}
