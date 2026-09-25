package io.messager.core.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A tenant's webhook endpoint. {@code secret} is the plaintext HMAC key held in memory only long
 * enough to sign a delivery (or to be shown once at creation); it is encrypted at rest by the store
 * and never included in {@link #toString()}. {@code contractVersion} 1 is the legacy body-only
 * signature + "inbound_message" payload; 2 is the timestamped signature + MESSAGE_RECEIVED contract.
 */
public record CallbackSubscription(CallbackSubscriptionId id, TenantId tenantId, String url, String secret, Instant createdAt,
                                   UUID integrationId, String description, Status status, int contractVersion,
                                   int consecutiveFailures, String pausedReason, Instant pausedAt, Instant updatedAt) {
    public enum Status { ACTIVE, PAUSED }

    public CallbackSubscription {
        if (tenantId == null) throw new IllegalArgumentException("callback subscription tenantId is required");
        if (url == null || url.isBlank()) throw new IllegalArgumentException("callback subscription url is required");
        if (secret == null || secret.isBlank()) throw new IllegalArgumentException("callback subscription secret is required");
        if (contractVersion != 1 && contractVersion != 2) throw new IllegalArgumentException("unsupported contract version");
        if (description == null) description = "";
        if (status == null) status = Status.ACTIVE;
    }

    public CallbackSubscription(CallbackSubscriptionId id, TenantId tenantId, String url, String secret, Instant createdAt) {
        this(id, tenantId, url, secret, createdAt, null, "", Status.ACTIVE, 1, 0, null, null, createdAt);
    }

    public static CallbackSubscription create(TenantId tenantId, String url, String secret) {
        return create(tenantId, url, secret, null, "", 1);
    }

    public static CallbackSubscription create(TenantId tenantId, String url, String secret, UUID integrationId, String description, int contractVersion) {
        Instant now = Instant.now();
        return new CallbackSubscription(CallbackSubscriptionId.newId(), tenantId, url, secret, now, integrationId, description,
            Status.ACTIVE, contractVersion, 0, null, null, now);
    }

    public boolean active() { return status == Status.ACTIVE; }

    @Override public String toString() {
        return "CallbackSubscription[id=" + id + ", tenantId=" + tenantId + ", status=" + status + ", secret=<redacted>]";
    }
}
