package io.messager.core.application;

import io.messager.core.domain.Tenant;
import io.messager.core.domain.TenantId;
import java.util.Optional;

public interface TenantRepository {
    Tenant save(Tenant tenant);
    Optional<Tenant> findById(TenantId id);
    Optional<Tenant> findByClientId(String clientId);
}
