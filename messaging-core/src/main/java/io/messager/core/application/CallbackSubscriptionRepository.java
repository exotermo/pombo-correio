package io.messager.core.application;

import io.messager.core.domain.CallbackSubscription;
import io.messager.core.domain.CallbackSubscriptionId;
import io.messager.core.domain.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CallbackSubscriptionRepository {
    CallbackSubscription save(CallbackSubscription subscription);
    Optional<CallbackSubscription> findById(CallbackSubscriptionId id);
    Optional<CallbackSubscription> findByIdForTenant(CallbackSubscriptionId id, TenantId tenantId);
    List<CallbackSubscription> findByTenantId(TenantId tenantId);

    /** Tenant-scoped filtered page (status and integrationId optional). */
    IntegrationRepository.Paged<CallbackSubscription> search(TenantId tenantId, String status, UUID integrationId, int page, int size);

    void update(TenantId tenantId, CallbackSubscriptionId id, String url, String description, int contractVersion);
    void replaceSecret(TenantId tenantId, CallbackSubscriptionId id, String secret);
    void pause(CallbackSubscriptionId id, String reason);
    /** Subscriptions paused with this reason (all tenants) — the auto-resume job probes the AUTO ones. */
    default List<CallbackSubscription> findPausedWithReason(String reason) { return List.of(); }
    void resume(TenantId tenantId, CallbackSubscriptionId id);
    /** Atomically increments and returns the consecutive-failure counter. */
    int recordFailure(CallbackSubscriptionId id);
    void recordSuccess(CallbackSubscriptionId id);
    /** Re-encrypts legacy plaintext secrets once a key is configured; returns how many rows were migrated. */
    int encryptLegacySecrets();
    long countPlaintextSecrets();
}
