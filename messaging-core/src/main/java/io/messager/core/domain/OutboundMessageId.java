package io.messager.core.domain;

import java.util.UUID;

// Also used as the job-queue id for the outbound queue (OutboundJob.id == OutboundMessage.id):
// the same "id doubles as idempotency key" pattern used for the durable job queue — this same
// UUID is what the WhatsApp adapter is asked to use as its own idempotency/correlation
// reference when sending.
public record OutboundMessageId(UUID value) {
    public static OutboundMessageId newId() { return new OutboundMessageId(UUID.randomUUID()); }
}
