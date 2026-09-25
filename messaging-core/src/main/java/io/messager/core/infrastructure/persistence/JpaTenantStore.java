package io.messager.core.infrastructure.persistence;

import io.messager.core.application.TenantRepository;
import io.messager.core.domain.Tenant;
import io.messager.core.domain.TenantId;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class JpaTenantStore implements TenantRepository {
    private final SpringTenantJpaRepository repository;

    public JpaTenantStore(SpringTenantJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Tenant save(Tenant tenant) {
        var entity = new TenantEntity(tenant.id().value(), tenant.name(), tenant.clientId(), tenant.clientSecretHash(), tenant.createdAt());
        repository.save(entity);
        return tenant;
    }

    @Override
    public Optional<Tenant> findById(TenantId id) {
        return repository.findById(id.value()).map(JpaTenantStore::toDomain);
    }

    @Override
    public Optional<Tenant> findByClientId(String clientId) {
        return repository.findByClientId(clientId).map(JpaTenantStore::toDomain);
    }

    private static Tenant toDomain(TenantEntity e) {
        return new Tenant(new TenantId(e.id), e.name, e.clientId, e.clientSecretHash, e.createdAt);
    }
}
