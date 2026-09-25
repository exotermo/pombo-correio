package io.messager.core.domain;

import java.util.UUID;

public record ConversationId(UUID value) {
    public static ConversationId newId() { return new ConversationId(UUID.randomUUID()); }
}
