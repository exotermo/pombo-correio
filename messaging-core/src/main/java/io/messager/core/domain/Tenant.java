package io.messager.core.domain;

import java.time.Instant;

// clientSecretHash is a hash (bcrypt), never the plaintext secret — the plaintext is only ever
// returned once, at creation time, by the use case that generates it.
public record Tenant(TenantId id, String name, String clientId, String clientSecretHash, Instant createdAt) {
    public Tenant {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("tenant name is required");
        if (clientId == null || clientId.isBlank()) throw new IllegalArgumentException("tenant clientId is required");
        if (clientSecretHash == null || clientSecretHash.isBlank()) throw new IllegalArgumentException("tenant clientSecretHash is required");
    }
}
