package io.messager.core.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OutboundJobTest {

    @Test
    void pendingSharesIdWithOutboundMessageId() {
        OutboundMessageId msgId = OutboundMessageId.newId();
        OutboundJob job = OutboundJob.pending(msgId);
        assertEquals(msgId, job.id());
        assertEquals(msgId, job.outboundMessageId());
        assertEquals(JobStatus.PENDING, job.status());
        assertEquals(OutboundJob.DEFAULT_MAX_ATTEMPTS, job.maxAttempts());
        assertEquals(0, job.attempt());
    }
}
