package io.messager.core.domain;

import java.time.Instant;

public record Conversation(ConversationId id, TenantId tenantId, ChannelIdentityId channelIdentityId,
                            ContactId contactId, ConversationStatus status, Instant createdAt) {
    public Conversation {
        if (tenantId == null) throw new IllegalArgumentException("conversation tenantId is required");
        if (channelIdentityId == null) throw new IllegalArgumentException("conversation channelIdentityId is required");
        if (contactId == null) throw new IllegalArgumentException("conversation contactId is required");
    }

    public static Conversation open(TenantId tenantId, ChannelIdentityId channelIdentityId, ContactId contactId) {
        return new Conversation(ConversationId.newId(), tenantId, channelIdentityId, contactId, ConversationStatus.ACTIVE, Instant.now());
    }
}
