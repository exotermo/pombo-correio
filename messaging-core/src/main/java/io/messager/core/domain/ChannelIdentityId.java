package io.messager.core.domain;

import java.util.UUID;

public record ChannelIdentityId(UUID value) {
    public static ChannelIdentityId newId() { return new ChannelIdentityId(UUID.randomUUID()); }
}
