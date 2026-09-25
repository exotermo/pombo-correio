package io.messager.core.domain;

import java.util.UUID;

public record TenantId(UUID value) {
    public static TenantId newId() { return new TenantId(UUID.randomUUID()); }
}
