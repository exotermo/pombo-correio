package io.messager.core.application;

import io.messager.core.domain.ChannelIdentityId;
import io.messager.core.domain.ContactId;
import io.messager.core.domain.Conversation;
import io.messager.core.domain.ConversationId;
import io.messager.core.domain.TenantId;
import java.util.Optional;

public interface ConversationRepository {
    Optional<Conversation> findById(ConversationId id);

    // Atomic get-or-create keyed by the conversations_channel_contact_uk constraint — same
    // race-safety requirement as ContactRepository.findOrCreate.
    Conversation findOrCreate(TenantId tenantId, ChannelIdentityId channelIdentityId, ContactId contactId);
}
