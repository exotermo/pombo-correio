package io.messager.core.domain;

import java.time.Instant;

// externalMessageId is the id the channel itself assigned (Baileys message key, etc.) —
// unique per ChannelIdentity, used to dedupe redelivered webhooks from the sidecar.
public record InboundMessage(InboundMessageId id, ConversationId conversationId, String externalMessageId,
                              String content, Instant receivedAt) {
    public InboundMessage {
        if (conversationId == null) throw new IllegalArgumentException("inbound message conversationId is required");
        if (externalMessageId == null || externalMessageId.isBlank()) throw new IllegalArgumentException("inbound message externalMessageId is required");
        if (content == null || content.isBlank()) throw new IllegalArgumentException("inbound message content is required");
    }

    public static InboundMessage receive(ConversationId conversationId, String externalMessageId, String content) {
        return new InboundMessage(InboundMessageId.newId(), conversationId, externalMessageId, content, Instant.now());
    }
}
