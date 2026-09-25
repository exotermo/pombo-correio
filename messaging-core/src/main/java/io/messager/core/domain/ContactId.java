package io.messager.core.domain;

import java.util.UUID;

public record ContactId(UUID value) {
    public static ContactId newId() { return new ContactId(UUID.randomUUID()); }
}
