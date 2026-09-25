package io.messager.core.application;

import io.messager.core.domain.ChannelType;
import io.messager.core.domain.InboundMessage;
import io.messager.core.domain.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface InboundMessageRepository {
    // Atomically inserts, or — if a message with the same (conversationId, externalMessageId)
    // already exists (inbound_messages_conversation_external_uk) — returns the existing row
    // untouched, in a single round trip (no separate SELECT, no find-then-insert race). Two
    // concurrent redeliveries of the same event must both observe exactly one of them as the
    // "fresh" insert and the other as a duplicate — never two rows, never a lost write.
    InsertResult insertIfAbsent(InboundMessage message);

    /** Tenant-scoped page of received messages, newest first; every filter is optional. */
    IntegrationRepository.Paged<InboundView> search(TenantId tenantId, UUID channelId, UUID contactId, Instant since, int page, int size);

    record InsertResult(InboundMessage message, boolean inserted) { }

    record InboundView(UUID id, UUID conversationId, UUID channelId, ChannelType channelType, UUID contactId, String contactExternalId,
                       String externalMessageId, String text, Instant receivedAt) { }
}
