package io.messager.core.application;

import io.messager.core.domain.ChannelType;
import io.messager.core.domain.Contact;
import io.messager.core.domain.ContactId;
import io.messager.core.domain.TenantId;
import java.util.List;
import java.util.Optional;

public interface ContactRepository {
    Optional<Contact> findById(ContactId id);

    List<Contact> findByTenantId(TenantId tenantId);

    /** Read-only lookup (no creation) of a contact by its channel identity. */
    Optional<Contact> find(TenantId tenantId, ChannelType channelType, String externalId);

    // Atomic get-or-create keyed by the contacts_tenant_channel_external_uk constraint — must
    // be race-safe under two concurrent callers resolving the same (tenantId, channelType,
    // externalId), never a separate find-then-insert.
    Contact findOrCreate(TenantId tenantId, ChannelType channelType, String externalId);

    // Scoped by tenant — a contact from another tenant must never be toggled by id alone.
    Optional<Contact> updateAllowed(ContactId id, TenantId tenantId, boolean allowed);
}
