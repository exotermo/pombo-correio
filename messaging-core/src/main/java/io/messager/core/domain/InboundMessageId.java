package io.messager.core.domain;

import java.util.UUID;

public record InboundMessageId(UUID value) {
    public static InboundMessageId newId() { return new InboundMessageId(UUID.randomUUID()); }
}
