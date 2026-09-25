package io.messager.core.domain;

import java.time.Instant;
import java.util.UUID;

public record ContactGroup(UUID id, TenantId tenantId, String name, Instant createdAt) { }
