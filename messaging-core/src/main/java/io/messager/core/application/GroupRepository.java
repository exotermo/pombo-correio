package io.messager.core.application;

import io.messager.core.domain.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GroupRepository {
    ContactGroup create(TenantId tenantId, String name);
    List<ContactGroup> findByTenant(TenantId tenantId);
    Optional<ContactGroup> findById(UUID id, TenantId tenantId);
    ContactGroup rename(UUID id, TenantId tenantId, String name);
    boolean delete(UUID id, TenantId tenantId);
    boolean addMember(UUID id, TenantId tenantId, ContactId contactId);
    boolean removeMember(UUID id, TenantId tenantId, ContactId contactId);
    List<ContactId> members(UUID id, TenantId tenantId);
}
