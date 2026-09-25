package io.messager.core.application;

import io.messager.core.domain.Integration;
import io.messager.core.domain.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface IntegrationRepository {
    Integration save(Integration integration, String secretHash, boolean rotateSecret);
    Optional<Integration> findByIdForTenant(UUID id, TenantId tenantId);
    Optional<Integration> findByClientId(String clientId);
    List<Integration> findByTenantId(TenantId tenantId);
    boolean slugExists(TenantId tenantId, String slug);
    Optional<String> secretHashByClientId(String clientId);
    void deleteSecret(UUID integrationId);
    void appendEvent(UUID integrationId, String eventType, String result, String details);
    long countEvents(UUID integrationId);

    /** Tenant-scoped filtered page. {@code sortColumn} must come from a fixed allowlist in the caller. */
    Paged<Integration> search(TenantId tenantId, String status, String text, String sortColumn, boolean ascending, int page, int size);
    Map<UUID, Stats> stats(List<UUID> integrationIds);
    Paged<Event> events(UUID integrationId, TenantId tenantId, int page, int size);

    record Paged<T>(List<T> items, long total) { }
    record Stats(long events, long failures, Instant lastEventAt) { }
    record Event(UUID id, String eventType, String result, String details, String requestId, Instant createdAt) { }
}
