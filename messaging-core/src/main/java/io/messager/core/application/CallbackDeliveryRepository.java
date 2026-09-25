package io.messager.core.application;

import io.messager.core.domain.CallbackDelivery;
import io.messager.core.domain.CallbackDeliveryId;
import io.messager.core.domain.CallbackSubscriptionId;
import io.messager.core.domain.JobStatus;
import io.messager.core.domain.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

// Same claim/retry shape as OutboundJobRepository — see its javadoc.
public interface CallbackDeliveryRepository {
    /** @return false when a delivery for the same (subscription, eventId) already exists (idempotent fan-out). */
    boolean insertIfAbsent(CallbackDelivery delivery);
    default void insert(CallbackDelivery delivery) { insertIfAbsent(delivery); }
    Optional<CallbackDelivery> findById(CallbackDeliveryId id);
    Optional<CallbackDelivery> claim(CallbackDeliveryId id, String workerId, Duration leaseDuration);
    void markRunning(CallbackDeliveryId id);
    void markDone(CallbackDeliveryId id, int statusCode);
    default void markDone(CallbackDeliveryId id) { markDone(id, 200); }
    void markFailed(CallbackDeliveryId id, String message);
    /** Schedules a retry after {@code delay}, or dead-letters when attempts are exhausted. */
    JobStatus retryOrDead(CallbackDeliveryId id, String message, Duration delay, Integer statusCode);
    default JobStatus retryOrDead(CallbackDeliveryId id, String message) { return retryOrDead(id, message, Duration.ofSeconds(10), null); }
    /** Puts a claimed delivery back without consuming an attempt (subscription paused mid-flight). */
    void release(CallbackDeliveryId id);
    List<CallbackDeliveryId> listClaimable(int limit);
    List<CallbackDeliveryId> requeueOrphaned();

    void recordAttempt(Attempt attempt);
    List<Attempt> attempts(CallbackDeliveryId id);
    /** Manual retry: dead/failed deliveries of the subscription (optionally one) go back to PENDING with a fresh attempt budget. */
    int requeueDead(CallbackSubscriptionId subscriptionId, UUID deliveryId);

    Optional<CallbackDelivery> findByIdForTenant(CallbackDeliveryId id, TenantId tenantId);
    IntegrationRepository.Paged<CallbackDelivery> search(TenantId tenantId, CallbackSubscriptionId subscriptionId, String status, int page, int size);
    Map<UUID, Stats> stats(List<UUID> subscriptionIds);
    /** Queue depth used by health/metrics. */
    long countPending();
    Instant oldestPendingAvailableAt();

    record Attempt(UUID id, UUID deliveryId, int attemptNo, Instant startedAt, long durationMs, String outcome, Integer httpStatus, String error, String requestId) { }
    record Stats(long pending, long dead, long done, Instant lastDeliveredAt, Instant lastFailureAt) { }
}
