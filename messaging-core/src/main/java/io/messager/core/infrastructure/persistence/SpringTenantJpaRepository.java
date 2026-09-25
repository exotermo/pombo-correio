package io.messager.core.infrastructure.persistence;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpringTenantJpaRepository extends JpaRepository<TenantEntity, UUID> {
    Optional<TenantEntity> findByClientId(String clientId);
}
