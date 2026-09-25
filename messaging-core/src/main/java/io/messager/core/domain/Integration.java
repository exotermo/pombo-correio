package io.messager.core.domain;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record Integration(UUID id, TenantId tenantId, String slug, String name, String description,
                          IntegrationType integrationType, String iconKey, String homepageUrl, String webhookUrl,
                          IntegrationStatus status, String clientId, Set<String> scopes,
                          Instant createdAt, Instant updatedAt, Instant lastSeenAt, Instant disabledAt) {
    public Integration {
        if (id == null || tenantId == null || slug == null || slug.isBlank() || name == null || name.isBlank()
            || integrationType == null || status == null || clientId == null || clientId.isBlank())
            throw new IllegalArgumentException("integration required fields are missing");
        scopes = Set.copyOf(scopes == null ? Set.of() : scopes);
    }
    public boolean active() { return status == IntegrationStatus.ACTIVE; }
    public Integration disable() { return withStatus(IntegrationStatus.DISABLED, Instant.now(), lastSeenAt); }
    public Integration enable() {
        if (status == IntegrationStatus.REVOKED) throw new IllegalStateException("revoked integrations cannot be enabled");
        return withStatus(IntegrationStatus.ACTIVE, null, lastSeenAt);
    }
    public Integration revoke() { return withStatus(IntegrationStatus.REVOKED, Instant.now(), lastSeenAt); }
    public Integration touch() { return withStatus(status, disabledAt, Instant.now()); }
    public Integration withDetails(String name, String description, String homepageUrl, String webhookUrl, Set<String> scopes) {
        return new Integration(id, tenantId, slug, name, description, integrationType, iconKey, homepageUrl, webhookUrl, status,
            clientId, scopes, createdAt, Instant.now(), lastSeenAt, disabledAt);
    }
    private Integration withStatus(IntegrationStatus next, Instant disabled, Instant seen) {
        return new Integration(id, tenantId, slug, name, description, integrationType, iconKey, homepageUrl, webhookUrl, next,
            clientId, scopes, createdAt, Instant.now(), seen, disabled);
    }
}
