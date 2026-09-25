package io.messager.core.infrastructure.persistence;

import io.messager.core.application.ChannelIdentityRepository;
import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ChannelStatus;
import io.messager.core.domain.ChannelType;
import io.messager.core.domain.TenantId;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class JpaChannelIdentityStore implements ChannelIdentityRepository {
    private final SpringChannelIdentityJpaRepository repository;
    private final io.messager.core.application.OperationalEvents events;

    public JpaChannelIdentityStore(SpringChannelIdentityJpaRepository repository, io.messager.core.application.OperationalEvents events) {
        this.repository = repository;
        this.events = events;
    }

    @Override
    public ChannelIdentity save(ChannelIdentity channelIdentity) {
        var entity = new ChannelIdentityEntity(
            channelIdentity.id().value(), channelIdentity.tenantId().value(),
            channelIdentity.channelType().name(), channelIdentity.externalRef(),
            channelIdentity.status().name(), channelIdentity.createdAt(),
            channelIdentity.pairedAt(), channelIdentity.version());
        // Registration writes encrypted credentials with JdbcTemplate in the same transaction;
        // flush this FK parent before JDBC inserts the child row.
        var saved = repository.saveAndFlush(entity);
        events.channelStatusChange(saved.channelType, saved.status);
        return toDomain(saved);
    }

    @Override
    public Optional<ChannelIdentity> findById(ChannelIdentityId id) {
        return repository.findById(id.value()).map(JpaChannelIdentityStore::toDomain);
    }

    @Override
    public Optional<ChannelIdentity> findByIdForTenant(ChannelIdentityId id, TenantId tenantId) {
        return repository.findByIdAndTenantId(id.value(), tenantId.value()).map(JpaChannelIdentityStore::toDomain);
    }

    @Override
    public List<ChannelIdentity> findByTenantId(TenantId tenantId) {
        return repository.findByTenantId(tenantId.value()).stream().map(JpaChannelIdentityStore::toDomain).toList();
    }

    @Override
    public List<ChannelIdentity> findByChannelType(ChannelType type) {
        return repository.findByChannelType(type.name()).stream().map(JpaChannelIdentityStore::toDomain).toList();
    }

    private static ChannelIdentity toDomain(ChannelIdentityEntity e) {
        return new ChannelIdentity(new ChannelIdentityId(e.id), new TenantId(e.tenantId),
            ChannelType.valueOf(e.channelType), e.externalRef, ChannelStatus.valueOf(e.status),
            e.createdAt, e.pairedAt, e.version);
    }
}
