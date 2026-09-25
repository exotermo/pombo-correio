package io.messager.core.domain;

import java.time.Instant;

// externalId is the channel's own identity format (E.164 phone number for WhatsApp, chat id
// for Telegram, etc.) — scoped per tenant, so two tenants can each have a Contact for the same
// real-world phone number without collision.
//
// allowed starts false: a brand-new contact is silent until the tenant explicitly allows it
// (W8 anti-spam/allowlist) — inbound messages from it are still persisted (audit trail), just
// not forwarded as a callback event, so a tenant can review before opting in to automation.
public record Contact(ContactId id, TenantId tenantId, ChannelType channelType, String externalId, boolean allowed, Instant createdAt) {
    public Contact {
        if (tenantId == null) throw new IllegalArgumentException("contact tenantId is required");
        if (channelType == null) throw new IllegalArgumentException("contact channelType is required");
        if (externalId == null || externalId.isBlank()) throw new IllegalArgumentException("contact externalId is required");
    }

    public static Contact create(TenantId tenantId, ChannelType channelType, String externalId) {
        return new Contact(ContactId.newId(), tenantId, channelType, externalId, false, Instant.now());
    }

    public Contact allow() {
        return new Contact(id, tenantId, channelType, externalId, true, createdAt);
    }

    public Contact block() {
        return new Contact(id, tenantId, channelType, externalId, false, createdAt);
    }
}
