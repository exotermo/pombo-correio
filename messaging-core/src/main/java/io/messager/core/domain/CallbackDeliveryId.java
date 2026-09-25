package io.messager.core.domain;

import java.util.UUID;

public record CallbackDeliveryId(UUID value) {
    public static CallbackDeliveryId newId() { return new CallbackDeliveryId(UUID.randomUUID()); }
}
