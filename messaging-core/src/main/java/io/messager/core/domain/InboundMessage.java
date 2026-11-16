package io.messager.core.domain;

import java.time.Instant;

// externalMessageId is the id the channel itself assigned (Baileys message key, etc.) —
// unique per ChannelIdentity, used to dedupe redelivered webhooks from the sidecar.
// sentAt = when the person sent it, by the channel's own clock (WhatsApp messageTimestamp); null when the channel did not
// say. receivedAt = when the core got it. The gap is how late a reply would be (sidecar or consumer was down).
public record InboundMessage(InboundMessageId id, ConversationId conversationId, String externalMessageId,
                              String content, Instant receivedAt, Instant sentAt) {
    public InboundMessage(InboundMessageId id, ConversationId conversationId, String externalMessageId, String content, Instant receivedAt) {
        this(id, conversationId, externalMessageId, content, receivedAt, null);
    }

    public InboundMessage {
        if (conversationId == null) throw new IllegalArgumentException("inbound message conversationId is required");
        if (externalMessageId == null || externalMessageId.isBlank()) throw new IllegalArgumentException("inbound message externalMessageId is required");
        if (content == null || content.isBlank()) throw new IllegalArgumentException("inbound message content is required");
    }

    public static InboundMessage receive(ConversationId conversationId, String externalMessageId, String content) {
        return receive(conversationId, externalMessageId, content, null);
    }

    public static InboundMessage receive(ConversationId conversationId, String externalMessageId, String content, Instant sentAt) {
        return new InboundMessage(InboundMessageId.newId(), conversationId, externalMessageId, content, Instant.now(), sentAt);
    }
}
