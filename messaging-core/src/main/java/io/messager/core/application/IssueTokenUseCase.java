package io.messager.core.application;

import io.messager.core.domain.AuditEvent;
import io.messager.core.domain.Integration;
import io.messager.core.domain.Tenant;
import java.util.List;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * client_credentials grant. Integration clients get their own scopes and a {@code token_use=integration}
 * token; tenant clients keep the legacy fixed scope set. Failures are indistinguishable to the caller
 * (no client enumeration) but integration-level failures are recorded for the tenant.
 */
public class IssueTokenUseCase {
    private static final List<String> DEFAULT_SCOPES = List.of("messages:send", "channels:manage", "callbacks:manage");

    private final TenantRepository tenants;
    private final PasswordEncoder passwordEncoder;
    private final AccessTokenIssuer tokenIssuer;
    private final IntegrationRepository integrations;
    private final AuditEventRepository audit;
    private final OperationalEvents events;

    public IssueTokenUseCase(TenantRepository tenants, PasswordEncoder passwordEncoder, AccessTokenIssuer tokenIssuer,
                             IntegrationRepository integrations, AuditEventRepository audit, OperationalEvents events) {
        this.tenants = tenants; this.passwordEncoder = passwordEncoder; this.tokenIssuer = tokenIssuer;
        this.integrations = integrations; this.audit = audit; this.events = events;
    }

    public AccessTokenIssuer.IssuedToken issue(String clientId, String clientSecret) {
        var integration = integrations.findByClientId(clientId);
        if (integration.isPresent()) return issueForIntegration(integration.get(), clientSecret);
        Tenant tenant = tenants.findByClientId(clientId).orElseThrow(() -> failed("unknown_client"));
        if (!passwordEncoder.matches(clientSecret, tenant.clientSecretHash())) throw failed("bad_secret");
        events.tokenIssued("technical");
        return tokenIssuer.issue(tenant.id(), tenant.clientId(), DEFAULT_SCOPES);
    }

    private AccessTokenIssuer.IssuedToken issueForIntegration(Integration value, String clientSecret) {
        if (!value.active()) {
            recordDenied(value, "integration is not active");
            throw failed("integration_inactive");
        }
        String hash = integrations.secretHashByClientId(value.clientId()).orElse(null);
        if (hash == null || !passwordEncoder.matches(clientSecret, hash)) {
            recordDenied(value, "invalid client secret");
            throw failed("bad_secret");
        }
        integrations.appendEvent(value.id(), "INTEGRATION_TOKEN_ISSUED", "SUCCESS", "OAuth2 client_credentials token issued");
        audit.append(AuditEvent.of(value.tenantId(), "INTEGRATION_TOKEN_ISSUED", "INTEGRATION", value.id().toString(), value.clientId(), "Access token issued")
            .withIntegration(value.id().toString()));
        events.tokenIssued("integration");
        return tokenIssuer.issue(value.tenantId(), value.clientId(), List.copyOf(value.scopes()), value.id().toString());
    }

    private void recordDenied(Integration value, String reason) {
        integrations.appendEvent(value.id(), "INTEGRATION_TOKEN_DENIED", "FAILURE", reason);
        audit.append(AuditEvent.outcome(value.tenantId(), "INTEGRATION_TOKEN_DENIED", "INTEGRATION", value.id().toString(), value.clientId(),
            "Token request rejected", AuditEvent.DENIED, reason).withIntegration(value.id().toString()));
    }

    private InvalidClientException failed(String reason) {
        events.tokenFailed(reason);
        return new InvalidClientException();
    }

    public static class InvalidClientException extends RuntimeException {
        public InvalidClientException() { super("invalid client_id or client_secret"); }
    }
}
