package io.messager.core.domain;

import java.time.Instant;

// Mirrors execution_jobs from the Hermes rewrite (ADR-013 there): a durable queue row separate
// from OutboundMessage (which stays the audit/result record). id and outboundMessageId carry
// the same UUID on purpose — that id is what the WhatsApp adapter is told to use as its own
// idempotency reference, so a redelivered job can never cause a duplicate send.
public record OutboundJob(OutboundMessageId id, OutboundMessageId outboundMessageId, JobStatus status,
                           short priority, int attempt, int maxAttempts, Instant availableAt,
                           String claimedBy, Instant claimedAt, Instant leaseExpiresAt,
                           String lastError, Instant createdAt, Instant updatedAt, long version) {

    public static final int DEFAULT_MAX_ATTEMPTS = 5;

    public OutboundJob {
        if (outboundMessageId == null) throw new IllegalArgumentException("outbound job outboundMessageId is required");
    }

    public static OutboundJob pending(OutboundMessageId outboundMessageId) {
        Instant now = Instant.now();
        return new OutboundJob(outboundMessageId, outboundMessageId, JobStatus.PENDING, (short) 0, 0,
            DEFAULT_MAX_ATTEMPTS, now, null, null, null, null, now, now, 0L);
    }
}
