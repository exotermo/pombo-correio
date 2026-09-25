package io.messager.core.application;

import io.messager.core.domain.ChannelIdentity;
import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.TenantId;
import io.messager.core.domain.ChannelType;
import java.util.List;
import java.util.Optional;

public interface ChannelIdentityRepository {
    ChannelIdentity save(ChannelIdentity channelIdentity);
    Optional<ChannelIdentity> findById(ChannelIdentityId id);
    Optional<ChannelIdentity> findByIdForTenant(ChannelIdentityId id, TenantId tenantId);
    List<ChannelIdentity> findByTenantId(TenantId tenantId);
    List<ChannelIdentity> findByChannelType(ChannelType type);
}
