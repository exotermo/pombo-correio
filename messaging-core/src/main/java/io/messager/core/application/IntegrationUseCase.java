package io.messager.core.application;

import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.Integration;
import io.messager.core.domain.IntegrationStatus;
import io.messager.core.domain.IntegrationType;
import io.messager.core.domain.TenantId;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tenant-scoped lifecycle of external integrations (AI agents, CRMs, ERPs and other
 * automations). Client secrets are generated here, returned once, and only their BCrypt hash is
 * stored. Every mutation writes both the per-integration event log and the append-only tenant
 * audit trail.
 */
public class IntegrationUseCase {
    public static final Set<String> ALLOWED_SCOPES = Set.of("messages:read", "messages:send", "messages:receive", "channels:read", "channels:manage", "contacts:read", "groups:read", "callbacks:receive", "audit:read", "tasks:read", "tasks:create", "tasks:execute");
    /** Initial grant for the generic AI-agent preset; deliberately excludes channels:manage and audit:read. */
    public static final Set<String> AI_AGENT_SCOPES = Set.of("messages:read", "messages:send", "messages:receive", "callbacks:receive", "tasks:read", "tasks:create", "tasks:execute");
    /** AI agents must never be able to manage channels or read the audit trail. */
    static final Set<String> FORBIDDEN_FOR_AI_AGENT = Set.of("channels:manage", "audit:read");
    static final Pattern SLUG = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}$");

    private final IntegrationRepository integrations;
    private final PasswordEncoder passwords;
    private final AuditEventRepository audit;
    private final OperationalEvents events;
    private final SecureRandom random = new SecureRandom();

    public IntegrationUseCase(IntegrationRepository integrations, PasswordEncoder passwords, AuditEventRepository audit, OperationalEvents events) {
        this.integrations = integrations; this.passwords = passwords; this.audit = audit; this.events = events;
    }

    @Transactional
    public Created create(TenantId tenantId, String slug, String name, String description, IntegrationType type, String iconKey,
                          String homepageUrl, String webhookUrl, Set<String> scopes, boolean aiAgentPreset, String actor) {
        if (slug == null || !SLUG.matcher(slug).matches())
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_slug", "slug must be 2-63 chars of a-z, 0-9 and '-'");
        if (integrations.slugExists(tenantId, slug))
            throw new ApiProblem(HttpStatus.CONFLICT, "integration_slug_conflict", "an integration with this slug already exists");
        IntegrationType effectiveType = aiAgentPreset ? IntegrationType.AI_AGENT : type;
        Set<String> requested = scopes == null || scopes.isEmpty() ? (aiAgentPreset ? AI_AGENT_SCOPES : Set.of()) : scopes;
        Set<String> safeScopes = validateScopes(requested, effectiveType);
        String secret = secret();
        String clientId = slug + "-" + randomSuffix();
        Instant now = Instant.now();
        Integration integration = new Integration(UUID.randomUUID(), tenantId, slug, name, description == null ? "" : description, effectiveType, iconKey, homepageUrl, webhookUrl,
            IntegrationStatus.ACTIVE, clientId, safeScopes, now, now, null, null);
        integrations.save(integration, passwords.encode(secret), false);
        integrations.appendEvent(integration.id(), "INTEGRATION_CREATED", "SUCCESS", "Integration created");
        audit.append(AuditEvent.of(tenantId, "INTEGRATION_CREATED", "INTEGRATION", integration.id().toString(), actor,
            "Integration created with scopes: " + String.join(",", new TreeSet<>(safeScopes))));
        return new Created(integration, secret);
    }

    /** Human-only edit. Scope changes are diffed into their own audit event. */
    @Transactional
    public Integration update(TenantId tenantId, UUID id, String name, String description, String homepageUrl, String webhookUrl, Set<String> scopes, String actor) {
        Integration current = require(tenantId, id);
        if (current.status() == IntegrationStatus.REVOKED) throw new ApiProblem(HttpStatus.CONFLICT, "integration_revoked", "revoked integrations cannot be changed");
        Set<String> nextScopes = scopes == null ? current.scopes() : validateScopes(scopes, current.integrationType());
        Integration updated = current.withDetails(name == null ? current.name() : name, description == null ? current.description() : description,
            homepageUrl == null ? current.homepageUrl() : homepageUrl, webhookUrl == null ? current.webhookUrl() : webhookUrl, nextScopes);
        integrations.save(updated, null, false);
        integrations.appendEvent(id, "INTEGRATION_UPDATED", "SUCCESS", "Integration details updated");
        audit.append(AuditEvent.of(tenantId, "INTEGRATION_UPDATED", "INTEGRATION", id.toString(), actor, "Integration details updated"));
        if (!nextScopes.equals(current.scopes())) {
            Set<String> added = new TreeSet<>(nextScopes); added.removeAll(current.scopes());
            Set<String> removed = new TreeSet<>(current.scopes()); removed.removeAll(nextScopes);
            String detail = "Scopes added: [" + String.join(",", added) + "] removed: [" + String.join(",", removed) + "]";
            integrations.appendEvent(id, "INTEGRATION_SCOPE_CHANGED", "SUCCESS", detail);
            audit.append(AuditEvent.of(tenantId, "INTEGRATION_SCOPE_CHANGED", "INTEGRATION", id.toString(), actor, detail));
        }
        return updated;
    }

    @Transactional
    public Integration setStatus(TenantId tenantId, UUID id, boolean enabled, String actor) {
        Integration current = require(tenantId, id);
        if (enabled && current.status() == IntegrationStatus.REVOKED)
            throw new ApiProblem(HttpStatus.CONFLICT, "integration_revoked", "revoked integrations cannot be enabled");
        Integration updated = integrations.save(enabled ? current.enable() : current.disable(), null, false);
        String action = enabled ? "INTEGRATION_ENABLED" : "INTEGRATION_DISABLED";
        integrations.appendEvent(id, action, "SUCCESS", "Integration status changed");
        audit.append(AuditEvent.of(tenantId, action, "INTEGRATION", id.toString(), actor, "Integration status changed"));
        return updated;
    }

    /** Permanent: the credential is destroyed and the integration can never authenticate again. */
    @Transactional
    public Integration revoke(TenantId tenantId, UUID id, String actor) {
        Integration current = require(tenantId, id);
        Integration updated = integrations.save(current.revoke(), null, false);
        integrations.deleteSecret(id);
        integrations.appendEvent(id, "INTEGRATION_REVOKED", "SUCCESS", "Integration revoked");
        audit.append(AuditEvent.of(tenantId, "INTEGRATION_REVOKED", "INTEGRATION", id.toString(), actor, "Integration revoked; credential destroyed"));
        return updated;
    }

    @Transactional
    public Created rotateSecret(TenantId tenantId, UUID id, String actor) {
        Integration current = require(tenantId, id);
        if (current.status() == IntegrationStatus.REVOKED) throw new ApiProblem(HttpStatus.CONFLICT, "integration_revoked", "revoked integrations cannot rotate secrets");
        String secret = secret();
        integrations.save(current, passwords.encode(secret), true);
        integrations.appendEvent(id, "INTEGRATION_SECRET_ROTATED", "SUCCESS", "Secret rotated");
        audit.append(AuditEvent.of(tenantId, "INTEGRATION_SECRET_ROTATED", "INTEGRATION", id.toString(), actor, "Secret rotated; previous secret invalidated"));
        return new Created(current, secret);
    }

    @Transactional
    public Integration heartbeat(TenantId tenantId, UUID id) {
        Integration current = require(tenantId, id);
        if (!current.active()) throw new ApiProblem(HttpStatus.CONFLICT, "integration_not_active", "integration is not active");
        Integration updated = integrations.save(current.touch(), null, false);
        integrations.appendEvent(id, "HEARTBEAT", "SUCCESS", "Integration heartbeat");
        events.heartbeat();
        return updated;
    }

    private Integration require(TenantId tenantId, UUID id) {
        return integrations.findByIdForTenant(id, tenantId).orElseThrow(() -> new java.util.NoSuchElementException("integration not found"));
    }

    static Set<String> validateScopes(Set<String> scopes, IntegrationType type) {
        Set<String> selected = scopes == null ? Set.of() : new LinkedHashSet<>(scopes);
        if (!ALLOWED_SCOPES.containsAll(selected))
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_scope", "integration requested an unsupported scope");
        if (type == IntegrationType.AI_AGENT && selected.stream().anyMatch(FORBIDDEN_FOR_AI_AGENT::contains))
            throw new ApiProblem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_scope", "scope is not permitted for AI agent integrations");
        return Set.copyOf(selected);
    }

    private String secret() { byte[] bytes = new byte[32]; random.nextBytes(bytes); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    private String randomSuffix() { byte[] bytes = new byte[8]; random.nextBytes(bytes); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).toLowerCase().replace('_', 'x').replace('-', 'y'); }
    public record Created(Integration integration, String clientSecret) { }
}
