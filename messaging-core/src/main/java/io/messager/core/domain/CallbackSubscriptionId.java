package io.messager.core.domain;

import java.util.UUID;

public record CallbackSubscriptionId(UUID value) {
    public static CallbackSubscriptionId newId() { return new CallbackSubscriptionId(UUID.randomUUID()); }
}
