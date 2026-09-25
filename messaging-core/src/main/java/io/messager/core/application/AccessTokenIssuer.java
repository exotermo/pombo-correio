package io.messager.core.application;

import io.messager.core.domain.TenantId;
import java.util.List;

public interface AccessTokenIssuer {
    IssuedToken issue(TenantId tenantId, String clientId, List<String> scopes);

    default IssuedToken issue(TenantId tenantId, String clientId, List<String> scopes, String integrationId) {
        return issue(tenantId, clientId, scopes);
    }

    record IssuedToken(String value, long expiresInSeconds) { }
}
