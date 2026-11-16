package io.messager.core.domain;

import java.time.Instant;

public record OutboundMessage(OutboundMessageId id, ConversationId conversationId, String content,
                               OutboundStatus status, String externalMessageId, String clientMessageId,
                               Instant createdAt, Instant sentAt, long version) {
    public OutboundMessage {
        if (conversationId == null) throw new IllegalArgumentException("outbound message conversationId is required");
        if (content == null || content.isBlank()) throw new IllegalArgumentException("outbound message content is required");
    }

    public static OutboundMessage pending(ConversationId conversationId, String content, String clientMessageId) {
        return new OutboundMessage(OutboundMessageId.newId(), conversationId, content, OutboundStatus.PENDING, null,
            clientMessageId, Instant.now(), null, 0L);
    }

    public static OutboundMessage pending(ConversationId conversationId, String content) {
        return pending(conversationId, content, null);
    }

    public OutboundMessage queued() {
        return new OutboundMessage(id, conversationId, content, OutboundStatus.QUEUED, externalMessageId, clientMessageId, createdAt, sentAt, version);
    }

    public OutboundMessage sent(String externalMessageId) {
        return new OutboundMessage(id, conversationId, content, OutboundStatus.SENT, externalMessageId, clientMessageId, createdAt, Instant.now(), version);
    }

    public OutboundMessage failed() {
        return new OutboundMessage(id, conversationId, content, OutboundStatus.FAILED, externalMessageId, clientMessageId, createdAt, sentAt, version);
    }

    public OutboundMessage withContent(String newContent) {
        return new OutboundMessage(id, conversationId, newContent, status, externalMessageId, clientMessageId, createdAt, sentAt, version);
    }

    public OutboundMessage withVersion(long newVersion) {
        return new OutboundMessage(id, conversationId, content, status, externalMessageId, clientMessageId, createdAt, sentAt, newVersion);
    }
}
