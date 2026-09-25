package io.messager.core.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SpringChannelIdentityJpaRepository extends JpaRepository<ChannelIdentityEntity, UUID> {
    Optional<ChannelIdentityEntity> findByIdAndTenantId(UUID id, UUID tenantId);
    List<ChannelIdentityEntity> findByTenantId(UUID tenantId);
    List<ChannelIdentityEntity> findByChannelType(String channelType);
}
