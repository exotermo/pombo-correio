package io.messager.core.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One durable webhook delivery job (same claim/lease/retry queue pattern as OutboundJob). Its id doubles
 * as the {@code X-Webhook-Id} header: stable across retries, so receivers can deduplicate. {@code payload}
 * is the exact body that gets signed and sent.
 */
public record CallbackDelivery(CallbackDeliveryId id, CallbackSubscriptionId callbackSubscriptionId,
                                String eventType, String payload, JobStatus status,
                                int attempt, int maxAttempts, Instant availableAt,
                                String claimedBy, Instant claimedAt, Instant leaseExpiresAt,
                                String lastError, Instant createdAt, Instant updatedAt, long version,
                                UUID eventId, String requestId, Integer lastStatusCode, Instant deliveredAt, Instant deadAt) {

    public static final int DEFAULT_MAX_ATTEMPTS = 5;

    public CallbackDelivery(CallbackDeliveryId id, CallbackSubscriptionId callbackSubscriptionId,
                            String eventType, String payload, JobStatus status,
                            int attempt, int maxAttempts, Instant availableAt,
                            String claimedBy, Instant claimedAt, Instant leaseExpiresAt,
                            String lastError, Instant createdAt, Instant updatedAt, long version) {
        this(id, callbackSubscriptionId, eventType, payload, status, attempt, maxAttempts, availableAt, claimedBy, claimedAt,
            leaseExpiresAt, lastError, createdAt, updatedAt, version, null, null, null, null, null);
    }

    public static CallbackDelivery pending(CallbackSubscriptionId subscriptionId, String eventType, String payload) {
        return pending(subscriptionId, eventType, payload, null, null, DEFAULT_MAX_ATTEMPTS);
    }

    public static CallbackDelivery pending(CallbackSubscriptionId subscriptionId, String eventType, String payload,
                                            UUID eventId, String requestId, int maxAttempts) {
        Instant now = Instant.now();
        return new CallbackDelivery(CallbackDeliveryId.newId(), subscriptionId, eventType, payload,
            JobStatus.PENDING, 0, maxAttempts, now, null, null, null, null, now, now, 0L, eventId, requestId, null, null, null);
    }
}
